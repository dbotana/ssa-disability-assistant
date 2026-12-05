// Interview state machine.
//
// Walks the flattened schema, expanding loops at runtime. Owns all control
// flow: branching on yes/no, entering/repeating/exiting loop groups, dynamic
// askIf skips, back, and jumpTo. The LLM never drives navigation.
//
// State shape (serializable — this is exactly what store.js persists):
//   {
//     answers: { [id]: value, [loopId]: [ {field: value}, ... ] },
//     cursor:  { node: <index into nodes>, phase, loopIndex, fieldIndex },
//     history: [ <cursor snapshots, most recent last> ],
//     skipped: [ <question ids> ],
//     pace:    { samples: [ <seconds per answered question> ], peak: <percent> },
//     catchUp: <true while filling gaps after the form choice changed>,
//     schema:  <SCHEMA_VERSION the cursor indexes into>
//   }
//
// Loop phases:
//   'entry'  asking entryPrompt / repeatPrompt
//   'field'  walking fields of the current loop item

import { flatten, SECTIONS, SCHEMA_VERSION, nodeActive, sectionActive, formsChosen, evalRule } from './schema.js';

export function createEngine(sections = SECTIONS, savedState = null, { now = null } = {}) {
  const clock = now ?? (() => Date.now() / 1000);
  const nodes = flatten(sections);

  const state = savedState
    ? structuredClone(savedState)
    : {
        schema: SCHEMA_VERSION,
        answers: {},
        cursor: { node: 0, phase: null, loopIndex: 0, fieldIndex: 0 },
        history: [],
        skipped: [],
        pace: { samples: [], peak: 0 }
      };

  // A state saved before pace tracking existed has neither field.
  if (!state.pace || !Array.isArray(state.pace.samples)) {
    state.pace = { samples: [], peak: 0 };
  }
  if (!state.answers || typeof state.answers !== 'object') state.answers = {};
  if (!Array.isArray(state.history)) state.history = [];
  if (!Array.isArray(state.skipped)) state.skipped = [];

  // -- helpers --------------------------------------------------------------

  const nodeAt = i => nodes[i] ?? null;

  /** Is this top-level node (plain question or whole loop) asked right now? */
  const active = node => nodeActive(node, state.answers);

  const itemsOf = node => (Array.isArray(state.answers[node.id]) ? state.answers[node.id] : []);

  function currentItem() {
    const node = nodeAt(state.cursor.node);
    if (!node || node.type !== 'loop') return null;
    const items = state.answers[node.id];
    return Array.isArray(items) ? items[state.cursor.loopIndex] ?? null : null;
  }

  /**
   * askIf for a loop field, evaluated against its own item — an empty one
   * when there is none yet, so the rule still reads item scope and never the
   * answer set by accident.
   *
   * A `reuse` field is asked only while none of the fields it would copy has
   * a value here, and only when there is an earlier item to copy from. That
   * keeps a session resumed from before the reuse question from being sent
   * back to it: its items have no same_place, but address/phone are already
   * set or null. The field has no askIf, so the prune pass never touches it.
   */
  function shouldAsk(q, scope, loop = null) {
    if (q.reuse) {
      const item = scope ?? {};
      if (!q.reuse.fields.every(id => item[id] === undefined)) return false;
      if (!loop || !reuseCandidate(loop.node, loop.itemIndex)) return false;
    }
    if (q.askIf == null) return true;
    try {
      return !!evalRule(q.askIf, { answers: state.answers, item: scope ?? {} });
    } catch {
      return true; // a throwing predicate must never strand the interview
    }
  }

  /** Fold a name the way two spellings of one place should meet. */
  function foldName(value) {
    return String(value ?? '')
      .toLowerCase()
      .normalize('NFKD')
      .replace(/\p{M}+/gu, '')
      .replace(/[^\p{L}\p{N}]+/gu, ' ')
      .trim()
      .replace(/\s+/g, ' ');
  }

  /**
   * The earlier item a `reuse` field would copy from, or null.
   *
   * The pool is the earlier items of this loop with at least one non-empty
   * value among the field's `reuse.fields`. When this item names its `match`
   * field, the latest earlier item with the same folded name wins; otherwise
   * the latest pooled item does.
   */
  function reuseCandidate(node, itemIndex) {
    const field = node.fields.find(f => f.reuse);
    if (!field || itemIndex == null) return null;
    const items = itemsOf(node);
    if (!Array.isArray(items) || itemIndex > items.length) return null;
    const { fields, match } = field.reuse;
    const hasValue = item => fields.some(id => item?.[id] != null && item[id] !== '');
    const pool = [];
    for (let i = 0; i < itemIndex && i < items.length; i++) {
      if (hasValue(items[i])) pool.push({ index: i, item: items[i] });
    }
    if (!pool.length) return null;
    const named = match ? foldName(items[itemIndex]?.[match]) : '';
    if (named) {
      for (let i = pool.length - 1; i >= 0; i--) {
        if (foldName(pool[i].item[match]) === named) return pool[i];
      }
    }
    return pool[pool.length - 1];
  }

  // -- pacing ---------------------------------------------------------------
  //
  // The estimate of time remaining is built from how long *this* user has
  // actually been taking, not from a fixed guess: a hands-free user on a slow
  // connection and a fast typist differ by more than a factor of three, and a
  // single number for both is worse than no number at all.
  //
  // Only the wall-clock gap between serving a question and receiving its
  // answer is sampled. It is deliberately not persisted across a save/resume
  // gap, and a sample longer than IDLE_CUTOFF is dropped entirely — a user who
  // walks away mid-interview would otherwise poison the average with a
  // twenty-minute "answer".

  const IDLE_CUTOFF = 180; // seconds; longer than this is a break, not thinking
  const PACE_WINDOW = 12;  // samples kept; recent pace beats lifetime average
  // Injected so goldens can pin pace samples to fixed timestamps.
  const secondsNow = () => clock();

  // Not part of `state`: a resumed interview starts timing fresh rather than
  // counting the hours the page was closed as one very slow answer.
  let lastAskedAt = null;

  /** Called when a question is handed to the caller, to start its clock. */
  function markAsked() {
    lastAskedAt = secondsNow();
  }

  /** Called when an answer arrives, to close the clock opened by markAsked. */
  function recordPace() {
    if (lastAskedAt == null) return;
    const elapsed = secondsNow() - lastAskedAt;
    lastAskedAt = null;
    if (!(elapsed > 0) || elapsed > IDLE_CUTOFF) return;
    state.pace.samples.push(elapsed);
    if (state.pace.samples.length > PACE_WINDOW) state.pace.samples.shift();
  }

  function snapshot() {
    state.history.push(structuredClone(state.cursor));
    // Bound the undo stack; nobody walks back further than this by voice.
    if (state.history.length > 200) state.history.shift();
  }

  // -- cursor movement ------------------------------------------------------
  //
  // One rule for landing anywhere: seek() moves to the first node at or after
  // an index that is active — belongs to a chosen form and passes its askIf —
  // whether it is a plain question or a whole loop. A loop is landed on at its
  // entry prompt.
  //
  // At a loop's entry prompt, cursor.loopIndex is always the number of items
  // already recorded: the index the next "yes" would open. back() relies on
  // that to know which items a rewound "yes" had created.

  function seek(from) {
    let i = from;
    while (i < nodes.length && (!active(nodes[i]) || (state.catchUp && settled(nodes[i])))) i += 1;
    // Catch-up ends when there are no gaps left to fill.
    if (i >= nodes.length) state.catchUp = false;
    const node = nodeAt(i);
    state.cursor = {
      node: i,
      phase: node?.type === 'loop' ? 'entry' : null,
      loopIndex: node?.type === 'loop' ? itemsOf(node).length : 0,
      fieldIndex: 0
    };
  }

  /**
   * Does this node already hold an answer? Only consulted in catch-up mode:
   * after the form choice changes, or when an old session is resumed, the
   * questions still to ask are scattered among ones already answered, and
   * walking forward must pass over the answered ones rather than ask them
   * again. A loop counts as answered once it has been visited at all.
   */
  function settled(node) {
    if (node.type === 'loop') return Array.isArray(state.answers[node.id]);
    return state.answers[node.id] !== undefined;
  }

  function openItem(node) {
    if (!Array.isArray(state.answers[node.id])) state.answers[node.id] = [];
    state.cursor.loopIndex = state.answers[node.id].length;
    state.answers[node.id].push({});
    state.cursor.phase = 'field';
    state.cursor.fieldIndex = 0;
  }

  /** The current item is finished; go back to "add another?". */
  function returnToEntry(node) {
    state.cursor.phase = 'entry';
    state.cursor.loopIndex = itemsOf(node).length;
    state.cursor.fieldIndex = 0;
  }

  /**
   * From cursor.fieldIndex, walk forward to the first field whose askIf holds.
   * Returns true if positioned on one, false if the item's fields are done.
   *
   * A field already copied by a "same place" yes is skipped here and only
   * here: fill, summary, prune and the resume search see the copied values as
   * ordinary answers.
   */
  function positionAtAskableField(node) {
    const item = currentItem() ?? {};
    const reused = f => node.fields.some(rf => rf.reuse && item[rf.id] === true
      && rf.reuse.fields.includes(f.id) && item[f.id] !== undefined);
    while (state.cursor.fieldIndex < node.fields.length) {
      const f = node.fields[state.cursor.fieldIndex];
      if (shouldAsk(f, item, { node, itemIndex: state.cursor.loopIndex }) && !reused(f)) return true;
      state.cursor.fieldIndex += 1;
    }
    return false;
  }

  /** Close the current loop (user said no at entry/repeat) and move on. */
  function closeLoop(node) {
    // A repeatPrompt "no" leaves the finished items in place; an entryPrompt
    // "no" on an untouched loop leaves an empty array, which reads as "none".
    if (!Array.isArray(state.answers[node.id])) state.answers[node.id] = [];
    seek(state.cursor.node + 1);
  }

  /**
   * The first position with nothing recorded, among the questions the current
   * answers make active.
   *
   * A loop counts as done once it holds an array, even an empty one — that is
   * what a "no" at its entry leaves behind — unless its last item is missing
   * a field that item should have.
   */
  function firstUnanswered() {
    for (let i = 0; i < nodes.length; i++) {
      const node = nodes[i];
      if (!active(node)) continue;
      if (node.type !== 'loop') {
        if (state.answers[node.id] === undefined) {
          return { node: i, phase: null, loopIndex: 0, fieldIndex: 0 };
        }
        continue;
      }
      const items = state.answers[node.id];
      if (!Array.isArray(items)) return { node: i, phase: 'entry', loopIndex: 0, fieldIndex: 0 };
      const last = items.length - 1;
      if (last < 0) continue;
      const item = items[last] ?? {};
      const fi = node.fields.findIndex(f => item[f.id] === undefined
        && shouldAsk(f, item, { node, itemIndex: last }));
      if (fi >= 0) return { node: i, phase: 'field', loopIndex: last, fieldIndex: fi };
    }
    return { node: nodes.length, phase: null, loopIndex: 0, fieldIndex: 0 };
  }

  // Position the cursor.
  if (!savedState) {
    seek(0);
  } else if (state.schema !== SCHEMA_VERSION || !state.cursor) {
    // Saved before the form question existed (or by an importer that could
    // not vouch for the cursor). Node indexes have moved since, so neither the
    // cursor nor the undo history means anything any more. Every such session
    // was a Starter Kit session.
    if (state.schema !== SCHEMA_VERSION && state.answers.forms === undefined) {
      state.answers.forms = 'ssa';
    }
    state.schema = SCHEMA_VERSION;
    state.history = [];
    state.cursor = firstUnanswered();
    state.catchUp = state.cursor.node < nodes.length;
  }

  // -- public surface -------------------------------------------------------

  /**
   * The question to ask right now, or null when the interview is complete.
   *
   * Callers poll this freely (the UI re-reads it on repeat, on redraw, after a
   * correction), so the pacing clock is armed only when the question actually
   * changes. Re-arming on every call would reset the timer each time the user
   * asked for a repeat and make them look artificially fast.
   */
  function current() {
    const q = buildCurrent();
    const key = q ? q.path.join('/') : null;
    if (key !== currentKey) {
      currentKey = key;
      if (q) markAsked(); else lastAskedAt = null;
    }
    return q;
  }

  let currentKey = null;

  function buildCurrent() {
    const node = nodeAt(state.cursor.node);
    if (!node) return null;

    if (node.type !== 'loop') {
      return {
        id: node.id,
        prompt: node.prompt,
        type: node.type,
        required: !!node.required,
        confirm: !!node.confirm,
        warn: node.warn,
        hint: node.hint,
        options: node.options,
        allowFuture: !!node.allowFuture,
        per: node.per ?? null,
        kind: node.kind ?? null,
        medical: node.medical ?? null,
        section: node.section,
        sectionTitle: node.sectionTitle,
        path: [node.id]
      };
    }

    if (state.cursor.phase === 'entry') {
      const items = state.answers[node.id];
      const isRepeat = Array.isArray(items) && items.length > 0;
      // An entry prompt that doubles as the first field ("What is the medical
      // condition...?") is asked as that field, so a spoken "diabetes" is an
      // answer rather than a failed yes/no. Only the first time: "another
      // one?" is still a yes/no.
      if (node.entryIsFirstField && !isRepeat) {
        const f = node.fields[0];
        return {
          id: `${node.id}__entry`,
          prompt: node.entryPrompt,
          type: f.type,
          required: !!f.required,
          confirm: !!f.confirm,
          warn: f.warn,
          hint: f.hint,
          options: f.options,
          allowFuture: !!f.allowFuture,
          per: f.per ?? null,
          kind: f.kind ?? null,
          medical: f.medical ?? null,
          section: node.section,
          sectionTitle: node.sectionTitle,
          loopId: node.id,
          loopPhase: 'entry',
          itemLabel: node.itemLabel,
          itemNumber: 1,
          path: [node.id, 'entry', 0]
        };
      }
      return {
        id: `${node.id}__entry`,
        prompt: isRepeat ? node.repeatPrompt : node.entryPrompt,
        type: 'yesno',
        required: false,
        confirm: false,
        medical: null,
        section: node.section,
        sectionTitle: node.sectionTitle,
        loopId: node.id,
        loopPhase: 'entry',
        itemLabel: node.itemLabel,
        itemNumber: (items?.length ?? 0) + 1,
        path: [node.id, 'entry', items?.length ?? 0]
      };
    }

    const f = node.fields[state.cursor.fieldIndex];
    if (!f) return null;
    const reuseFrom = f.reuse
      ? (() => {
          const cand = reuseCandidate(node, state.cursor.loopIndex);
          if (!cand) return null;
          return {
            label: f.reuse.match ? cand.item[f.reuse.match] ?? null : null,
            values: Object.fromEntries(f.reuse.fields.map(id => [id, cand.item[id] ?? null]))
          };
        })()
      : null;
    return {
      id: f.id,
      prompt: f.prompt,
      shortPrompt: f.shortPrompt ?? null,
      type: f.type,
      required: !!f.required,
      confirm: !!f.confirm,
      warn: f.warn,
      hint: f.hint,
      options: f.options,
      allowFuture: !!f.allowFuture,
      per: f.per ?? null,
      kind: f.kind ?? null,
      medical: f.medical ?? null,
      section: node.section,
      sectionTitle: node.sectionTitle,
      loopId: node.id,
      loopPhase: 'field',
      itemLabel: node.itemLabel,
      itemNumber: state.cursor.loopIndex + 1,
      reuseFrom,
      path: [node.id, state.cursor.loopIndex, f.id]
    };
  }

  /** Record a value for the current question and advance. Returns the next. */
  function submit(value) {
    const node = nodeAt(state.cursor.node);
    if (!node) return null;
    recordPace();
    snapshot();

    if (node.type !== 'loop') {
      state.answers[node.id] = value;
      seek(state.cursor.node + 1);
      return current();
    }

    if (state.cursor.phase === 'entry') {
      const answersFirstField = node.entryIsFirstField
        && typeof value !== 'boolean' && value != null && itemsOf(node).length === 0;
      if (answersFirstField) {
        // The entry was asked as the first field: its answer opens the item
        // and fills that field.
        openItem(node);
        currentItem()[node.fields[0].id] = value;
        state.cursor.fieldIndex = 1;
        if (!positionAtAskableField(node)) returnToEntry(node);
      } else if (value === true) {
        openItem(node);
        if (!positionAtAskableField(node)) returnToEntry(node);
      } else {
        closeLoop(node);
      }
      return current();
    }

    const item = currentItem();
    const f = node.fields[state.cursor.fieldIndex];
    if (item && f) {
      item[f.id] = value;
      // A "yes" on a reuse question copies the earlier item's values. They
      // are values, not links: changing provider 1 later leaves provider 2
      // alone. A later change to "no" also leaves the copies in place; the
      // user changes the address or phone directly, as with any answer.
      if (f.reuse && value === true) {
        const cand = reuseCandidate(node, state.cursor.loopIndex);
        if (cand) for (const id of f.reuse.fields) item[id] = cand.item[id] ?? null;
      }
    }
    state.cursor.fieldIndex += 1;
    if (!positionAtAskableField(node)) returnToEntry(node);
    return current();
  }

  /** Leave the current question unanswered and advance. */
  function skip() {
    const q = current();
    if (!q) return null;
    if (!state.skipped.includes(q.id)) state.skipped.push(q.id);
    // A skipped loop entry means "no more".
    if (q.loopPhase === 'entry') return submit(false);
    return submit(null);
  }

  /** Step back to the previous question, discarding its answer. */
  function back() {
    // History entries can point at a node a changed answer has since
    // switched off; those are not questions any more, so pass over them.
    let prev = state.history.pop();
    while (prev && prev.node < nodes.length && !active(nodes[prev.node])) prev = state.history.pop();
    if (!prev) return current();
    state.cursor = prev;
    const q = current();
    if (q) {
      // Discard the answer we are about to re-ask, so askIf re-evaluates clean.
      if (q.loopPhase === 'field') {
        const item = currentItem();
        if (item) {
          const field = nodeAt(state.cursor.node)?.fields?.find(f => f.id === q.id);
          // Stepping back over a "same place" yes withdraws the copies with
          // it. A "no" made no copies, so the address and phone the user
          // entered stay.
          const reuseYes = !!field?.reuse && item[q.id] === true;
          delete item[q.id];
          if (reuseYes) for (const id of field.reuse.fields) delete item[id];
        }
      } else if (q.loopPhase === 'entry') {
        const node = nodeAt(state.cursor.node);
        const items = state.answers[node.id];
        // Undo an item opened by the yes we are walking back over.
        if (Array.isArray(items) && items.length > state.cursor.loopIndex) {
          items.length = state.cursor.loopIndex;
        }
      } else {
        delete state.answers[q.id];
      }
    }
    return q;
  }

  /**
   * Jump to a specific question id, for the review-and-correct pass.
   *
   * Loop field ids are only unique within their loop — `name` and `phone`
   * appear in several — so a caller that knows which group it means passes
   * `loopId` to scope the search. Without it, the first match wins, which is
   * the historical behaviour used for the missing-required walk.
   */
  function jumpTo(questionId, loopIndex = 0, loopId = null) {
    for (let i = 0; i < nodes.length; i++) {
      const node = nodes[i];
      if (node.type !== 'loop') {
        if (loopId) continue;
        if (node.id === questionId) {
          // A question the chosen forms do not ask is not there to correct.
          if (!active(node)) return null;
          snapshot();
          state.cursor = { node: i, phase: null, loopIndex: 0, fieldIndex: 0 };
          return current();
        }
        continue;
      }
      if (loopId && node.id !== loopId) continue;
      // Field ids repeat across loops (`employer` is in both job lists), so an
      // inactive loop is passed over rather than matched.
      if (!active(node)) continue;
      const fi = node.fields.findIndex(f => f.id === questionId);
      if (fi >= 0) {
        // Never point the cursor at an item that does not exist.
        const items = state.answers[node.id];
        if (!Array.isArray(items) || loopIndex >= items.length) return null;
        snapshot();
        state.cursor = { node: i, phase: 'field', loopIndex, fieldIndex: fi };
        return current();
      }
      if (node.id === questionId) {
        snapshot();
        state.cursor = { node: i, phase: 'entry', loopIndex: itemsOf(node).length, fieldIndex: 0 };
        return current();
      }
    }
    return null;
  }

  /** Where the walk is now, to hand back to restoreCursor() later. */
  function cursorSnapshot() {
    return structuredClone(state.cursor);
  }

  /**
   * Put the walk back where a detour found it.
   *
   * A correction jumps to the question being corrected, and without this the
   * cursor stays there: a session saved afterwards resumes at the corrected
   * question and walks forward through everything after it again. The undo
   * entry jumpTo() pushed is dropped too, so `back` does not step into the
   * detour.
   */
  function restoreCursor(saved) {
    if (saved) rewind(state, saved);
  }

  function rewind(target, saved) {
    const top = target.history.at(-1);
    if (top && JSON.stringify(top) === JSON.stringify(saved)) target.history.pop();
    target.cursor = structuredClone(saved);
  }

  /**
   * Write one answer in place, without moving the cursor.
   *
   * This is what a correction is: the user is fixing a value they already
   * gave, and the forward walk should stay exactly where it was. Using
   * submit() here would advance the interview into whatever question happens
   * to follow the corrected one.
   */
  function setAnswer(questionId, value, { loopId = null, loopIndex = 0 } = {}) {
    if (loopId) {
      const node = nodes.find(n => n.id === loopId && n.type === 'loop');
      if (!node) return false;
      if (!node.fields.some(f => f.id === questionId)) return false;
      const items = state.answers[loopId];
      if (!Array.isArray(items) || !items[loopIndex]) return false;
      const field = node.fields.find(f => f.id === questionId);
      items[loopIndex][questionId] = value;
      // A correction that turns a reuse question to "yes" copies again; a
      // change to "no" leaves the copied values in place.
      if (field?.reuse && value === true) {
        const cand = reuseCandidate(node, loopIndex);
        if (cand) for (const id of field.reuse.fields) items[loopIndex][id] = cand.item[id] ?? null;
      }
      pruneInactive();
      return true;
    }
    const node = nodes.find(n => n.id === questionId && n.type !== 'loop');
    if (!node) return false;
    state.answers[questionId] = value;
    // A corrected answer may re-open questions an askIf had closed off.
    const idx = state.skipped.indexOf(questionId);
    if (idx >= 0 && value != null && value !== '') state.skipped.splice(idx, 1);
    pruneInactive();
    return true;
  }

  /**
   * Drop answers whose own askIf no longer holds, after a changed answer.
   * Rules that mention the form choice are exempt: an answer from a form that
   * was un-chosen is kept, so choosing it again loses nothing. That is both
   * the section's `forms` list (which pruneInactive never looked at) and an
   * askIf of `{ form: … }`.
   */
  const mentionsForm = r => r != null && typeof r === 'object' && ('form' in r
    || ['and', 'or'].some(k => Array.isArray(r[k]) && r[k].some(mentionsForm))
    || mentionsForm(r.not));

  function pruneInactive() {
    const holds = rule => {
      try { return !!evalRule(rule, { answers: state.answers }); } catch { return true; }
    };
    let changed = true;
    while (changed) {
      changed = false;
      for (const node of nodes) {
        if (node.askIf != null && !mentionsForm(node.askIf)
            && node.id in state.answers && !holds(node.askIf)) {
          delete state.answers[node.id];
          changed = true;
          continue;
        }
        if (node.type !== 'loop' || !Array.isArray(state.answers[node.id])) continue;
        for (const item of state.answers[node.id]) {
          if (!item) continue;
          for (const f of node.fields) {
            if (f.askIf != null && !mentionsForm(f.askIf) && f.id in item && !shouldAsk(f, item)) {
              delete item[f.id];
              changed = true;
            }
          }
        }
      }
    }
  }

  /** Is there a question behind the cursor to step back to? */
  function canBack() {
    return state.history.length > 0;
  }

  /** The node index of the first active question with nothing recorded. */
  function firstGap() {
    return firstUnanswered().node;
  }

  /** Put a cursor left on a question a change switched off onto the next one. */
  function settleCursor() {
    if (state.cursor.node < nodes.length && !active(nodes[state.cursor.node])) {
      seek(state.cursor.node);
    }
  }

  /**
   * The questions that were skipped and are still blank, in schema order.
   *
   * "Skipped" is exact: the id is in `skipped`, the answer is exactly null
   * (what skip() writes), and the question is still active. A question never
   * reached (undefined) is not skipped, and a loop's entry prompt is never
   * offered.
   */
  function skippedTargets() {
    const out = [];
    for (const node of nodes) {
      if (!active(node)) continue;
      if (node.type !== 'loop') {
        if (state.skipped.includes(node.id) && state.answers[node.id] === null) {
          out.push({ id: node.id, prompt: node.prompt, loopId: null, loopIndex: 0 });
        }
        continue;
      }
      const items = state.answers[node.id];
      if (!Array.isArray(items)) continue;
      items.forEach((item, idx) => {
        if (!item) return;
        for (const f of node.fields) {
          if (state.skipped.includes(f.id) && item[f.id] === null
              && shouldAsk(f, item, { node, itemIndex: idx })) {
            out.push({ id: f.id, prompt: f.prompt, loopId: node.id, loopIndex: idx });
          }
        }
      });
    }
    return out;
  }

  /**
   * The recorded items of a loop, for naming them aloud ("provider 2, City
   * Clinic"). Returns [] for a loop with nothing in it, never null.
   */
  function listItems(loopId) {
    const node = nodes.find(n => n.id === loopId && n.type === 'loop');
    if (!node) return [];
    const items = state.answers[loopId];
    if (!Array.isArray(items)) return [];
    return items.map((item, index) => ({
      index,
      number: index + 1,
      itemLabel: node.itemLabel,
      // The first field is the name-ish one in every loop in this schema, and
      // is what a person uses to tell two items apart out loud.
      title: item?.[node.fields[0].id] ?? null,
      values: structuredClone(item ?? {})
    }));
  }

  /**
   * Delete one item from a loop.
   *
   * Removing an element renumbers every item after it, so any cursor holding
   * a loopIndex into this loop has to be repaired or it silently starts
   * pointing at a different person's answers. That means the live cursor and
   * every snapshot in the undo history:
   *
   *   - an index after the removed one shifts down by one
   *   - an index *equal* to it refers to something that no longer exists, so
   *     it is clamped back to the loop entry, where "add another?" is asked
   *
   * Returns false if the loop or the item does not exist.
   */
  function removeItem(loopId, loopIndex) {
    const nodeIndex = nodes.findIndex(n => n.id === loopId && n.type === 'loop');
    if (nodeIndex < 0) return false;
    const items = state.answers[loopId];
    if (!Array.isArray(items) || loopIndex < 0 || loopIndex >= items.length) return false;

    items.splice(loopIndex, 1);

    const repair = cursor => {
      if (cursor.node !== nodeIndex) return cursor;
      if (cursor.loopIndex > loopIndex) {
        cursor.loopIndex -= 1;
      } else if (cursor.loopIndex === loopIndex) {
        // The item this cursor was inside is gone. Park it on the entry
        // prompt rather than on a neighbour's half-answered fields.
        cursor.phase = 'entry';
        cursor.loopIndex = items.length;
        cursor.fieldIndex = 0;
      }
      return cursor;
    };

    repair(state.cursor);
    state.history = state.history.map(repair);
    return true;
  }

  /**
   * Progress, counted in individual questions rather than schema nodes.
   *
   * A loop is not one unit: a provider list with eight entries is forty
   * questions, and counting it as one made the percentage sit still for
   * several minutes in the middle of the interview. So each loop contributes
   * its *actual* items times its askable fields, plus one entry prompt per
   * item and one closing "any more?".
   *
   * That makes the denominator grow as the user adds items, which is exactly
   * the thing that would make a spoken percentage walk backward. Two things
   * keep it from doing so:
   *
   *   - a loop not yet reached is budgeted at one item, so arriving at it and
   *     saying yes does not come as a surprise to the total;
   *   - the reported `percent` is a high-water mark held in state. When the
   *     honest fraction dips because a ninth provider was added, the spoken
   *     number holds still instead of retreating. `rawPercent` carries the
   *     un-clamped value for anything that would rather have the truth.
   *
   * Holding still is the correct failure: the user who keeps adding items is
   * genuinely not getting closer to the end, and "still about 60 percent" is
   * an honest thing to hear.
   */
  function progress() {
    const { answered, total } = countQuestions();
    const done = Math.min(answered, total);
    const raw = total ? Math.round((done / total) * 100) : 100;

    // Never announce a smaller number than last time.
    if (raw > state.pace.peak) state.pace.peak = raw;
    const percent = Math.min(state.pace.peak, 100);

    // Sections are numbered among those the chosen forms use, so "section 4 of
    // 19" means the same thing whichever form is being filled out. Until the
    // form question is answered there is no honest count to give.
    const node = nodeAt(state.cursor.node);
    const used = sections.filter(s => sectionActive(s, state.answers));
    const chosen = formsChosen(state.answers);
    return {
      section: node?.section ?? null,
      sectionTitle: node?.sectionTitle ?? null,
      sectionNumber: chosen ? (node ? used.findIndex(s => s.id === node.section) + 1 : used.length) : null,
      sectionCount: chosen ? used.length : null,
      answered: done,
      remaining: Math.max(0, total - done),
      total,
      percent,
      rawPercent: raw,
      secondsRemaining: estimateSeconds(Math.max(0, total - done))
    };
  }

  /**
   * Walk the whole schema and count questions on both sides of the cursor.
   *
   * askIf predicates are evaluated as they would be at ask time, so a branch
   * the user has already closed off (no workers' comp claim, no spouse) drops
   * out of the total rather than sitting in it as work that will never happen.
   * Predicates for questions not yet reached are evaluated against the answers
   * so far, which is the best guess available; they are re-evaluated on every
   * call, so the estimate sharpens as the interview goes.
   */
  function countQuestions() {
    let total = 0;
    let answered = 0;
    const cursor = state.cursor;

    for (let i = 0; i < nodes.length; i++) {
      const node = nodes[i];
      const past = i < cursor.node;
      const current = i === cursor.node;

      if (!active(node)) continue;
      if (node.type !== 'loop') {
        total += 1;
        if (past) answered += 1;
        continue;
      }

      const items = Array.isArray(state.answers[node.id]) ? state.answers[node.id] : null;

      // Fields of an item, counting only those its own answers keep askable.
      const fieldsFor = (item, idx) => node.fields.reduce((n, f) =>
        n + (shouldAsk(f, item ?? {}, idx == null ? null : { node, itemIndex: idx }) ? 1 : 0), 0);

      // Each item costs its entry prompt plus its fields. An entry prompt that
      // doubles as the first field makes the first item one question cheaper;
      // "another one?" is still a question of its own.
      const entryCost = 1;
      const firstFree = node.entryIsFirstField ? 1 : 0;
      const itemCost = (item, idx) => entryCost + fieldsFor(item, idx) - (idx === 0 ? firstFree : 0);

      if (past) {
        // Settled: however many items it ended up with, plus the entry prompt
        // for each and the final "no". All of it is behind the cursor.
        const list = items ?? [];
        let cost = entryCost; // the closing "any more?", answered no
        list.forEach((item, idx) => { cost += itemCost(item, idx); });
        total += cost;
        answered += cost;
        continue;
      }

      if (!current) {
        // Not yet reached. Budget one item so that walking into it and saying
        // yes does not inflate the total mid-interview. A loop the user will
        // decline costs one question instead of the budgeted item — an
        // over-estimate, which is the safe direction for a time estimate.
        total += itemCost(null, 0);
        continue;
      }

      // The loop the cursor is inside. Completed items are fully counted and
      // fully answered; the open item is counted whole and credited for the
      // fields already walked past.
      const list = items ?? [];
      const openIndex = cursor.phase === 'field' ? cursor.loopIndex : -1;

      list.forEach((item, idx) => {
        const cost = itemCost(item, idx);
        total += cost;
        if (idx < openIndex || cursor.phase === 'entry') answered += cost;
        else if (idx === openIndex) answered += cost - fieldsFor(item, idx) + fieldsAnsweredIn(node, item, idx);
      });

      if (cursor.phase === 'entry') {
        // Sitting on "another one?". Budget one more item if the loop is
        // empty (they will almost certainly say yes to the first), otherwise
        // just the entry prompt itself.
        total += list.length === 0 ? itemCost(null, 0) : entryCost;
      } else {
        total += entryCost; // the closing "any more?" still to come
      }
    }

    return { answered, total };
  }

  /** Fields of the open item the cursor has already walked past. */
  function fieldsAnsweredIn(node, item, itemIndex) {
    let n = 0;
    for (let i = 0; i < state.cursor.fieldIndex && i < node.fields.length; i++) {
      if (shouldAsk(node.fields[i], item ?? {}, { node, itemIndex })) n += 1;
    }
    return n;
  }

  /**
   * Seconds of interview left, or null until there is enough evidence.
   *
   * Two samples is not a pace — the first question of the interview is always
   * slow (the user is still working out what the tone means) and the second is
   * often fast. Below MIN_SAMPLES the honest answer is "I do not know yet",
   * and callers say so rather than reading out a number built from noise.
   *
   * The median is used rather than the mean because one 90-second answer —
   * hunting for an insurance card, re-reading a prompt — should not double the
   * estimate for the remaining forty questions.
   */
  const MIN_SAMPLES = 4;

  function estimateSeconds(remaining) {
    const samples = state.pace.samples;
    if (samples.length < MIN_SAMPLES) return null;
    const sorted = [...samples].sort((a, b) => a - b);
    const mid = Math.floor(sorted.length / 2);
    const median = sorted.length % 2
      ? sorted[mid]
      : (sorted[mid - 1] + sorted[mid]) / 2;
    return Math.round(median * remaining);
  }

  /** Required questions with no recorded answer, for the review pass. */
  function missingRequired() {
    const missing = [];
    for (const node of nodes) {
      if (!active(node)) continue;
      if (node.type === 'loop') {
        const items = state.answers[node.id] ?? [];
        items.forEach((item, idx) => {
          for (const f of node.fields) {
            if (!f.required) continue;
            if (!shouldAsk(f, item, { node, itemIndex: idx })) continue;
            if (item[f.id] == null || item[f.id] === '') {
              missing.push({ id: f.id, prompt: f.prompt, loopId: node.id, loopIndex: idx });
            }
          }
        });
        continue;
      }
      if (!node.required) continue;
      if (state.answers[node.id] == null || state.answers[node.id] === '') {
        missing.push({ id: node.id, prompt: node.prompt });
      }
    }
    return missing;
  }

  /**
   * Move to the first active question with nothing recorded.
   *
   * Used when the form choice changes after the fact: questions that belong
   * to a newly added form sit behind the cursor, and a forward walk would
   * never reach them. Also how an imported file with no usable cursor finds
   * its place.
   */
  function rewalk() {
    snapshot();
    state.cursor = firstUnanswered();
    state.catchUp = state.cursor.node < nodes.length;
    return current();
  }

  return {
    current,
    submit,
    rewalk,
    skip,
    back,
    jumpTo,
    cursorSnapshot,
    restoreCursor,
    setAnswer,
    canBack,
    firstGap,
    settleCursor,
    skippedTargets,
    listItems,
    removeItem,
    progress,
    missingRequired,
    answers: () => structuredClone(state.answers),
    isComplete: () => state.cursor.node >= nodes.length,
    // `returnTo` is the cursorSnapshot() of a detour still open: the copy is
    // the state as restoreCursor() will leave it, which is what a save made
    // in the middle of a correction should keep.
    getState: ({ returnTo = null } = {}) => {
      const copy = structuredClone(state);
      if (returnTo) rewind(copy, returnTo);
      return copy;
    },
    reset: () => {
      state.answers = {};
      seek(0);
      state.history = [];
      state.skipped = [];
      state.pace = { samples: [], peak: 0 };
      state.catchUp = false;
      lastAskedAt = null;
      return current();
    }
  };
}
