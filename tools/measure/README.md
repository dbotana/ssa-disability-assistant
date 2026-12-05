# The three-provider measurement

These scenarios are one synthetic case, scripted, run through the same turn
runner as the goldens. Nothing here is a recording of a real person. The phone
numbers use the fictional 555-01xx range.

The case is a blind voice user adding three providers, all at the same
hospital: Boston Children's Hospital, Doctor Ana Lee, and Boston Children's
Hospital again. "Before" is `three-providers-before.yaml`, which runs only at
commit `c0dacee7` and earlier: the reuse question changes the script. The three
"after" files hold the same answers:

- `three-providers-reuse.yaml` says yes to "same place" for providers 2 and 3;
- `three-providers-reuse-screen.yaml` is the same script with the screen
  read-back style;
- `three-providers-no-reuse.yaml` says no to "same place" and says the address
  and phone again.

Each ends with the same `answers` block, plus `same_place` on the after runs,
so every run reaches the same form data.

## As printed

`node tools/spoken-words.mjs tools/measure/three-providers-before.yaml` at
`c0dacee7dda2c5c3f9660824f8416eb3efd0650b`:

```
three providers before reuse: pass · 50 utterances · 720 words · 3863 characters · 39 user turns
```

`node tools/spoken-words.mjs tools/measure/three-providers-reuse.yaml tools/measure/three-providers-reuse-screen.yaml tools/measure/three-providers-no-reuse.yaml`
on the working tree built from the same commit (the owner commits between
runs, so there is no after-commit hash yet):

```
three providers with reuse: pass · 48 utterances · 644 words · 3503 characters · 35 user turns
three providers with reuse, screen read-back: pass · 31 utterances · 514 words · 2820 characters · 35 user turns
three providers without reuse: pass · 56 utterances · 708 words · 3805 characters · 43 user turns
```

## What the numbers mean, and what they do not

The tool counts the words the app speaks, the characters in them, the number
of spoken utterances, and the `say` and `type` steps the user must take. It
does not time a real person, and it does not measure understanding, patience,
or the effort of finding the Talk button. The read-back confirmations are
scripted the same way in every run; a real user may accept some answers with
the space bar or decline them.

One more limit: the "after" runs use the working tree, not an installed
build. The owner commits between runs.
