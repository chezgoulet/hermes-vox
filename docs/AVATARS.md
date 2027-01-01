# Avatars

An avatar is a body the agent can wear. It is a form, not a character: who is speaking is always
Hermes, and a form never brings a name, a voice or a personality of its own. Forms are built into the
app. To add one, open a pull request.

## What the app does, and what a form does

| Part | File (`android/app/src/main/java/com/hermesvox/avatar/`) | Does |
|---|---|---|
| Form | `AvatarForm.kt`, `Axolotl.kt` | What the body is made of, and how it holds itself |
| Engine | `AvatarEngine.kt` | Moves the particles. Decides where the body looks, what it reaches for and when it sniffs; turns it into an object and back |
| Objects | `objects/` | What the work looks like: a globe, a book, a terminal, and every classic shape |
| Cast | `AvatarCast.kt` | Which object stands for which tool |
| Director | `AvatarDirector.kt` | When to do what. An object stays long enough to be seen, and the person never waits |
| Settings | `AvatarControls.kt`, `AvatarSettingsPanel.kt` | One table of settings, and the rows drawn from it |
| Drawing | `AvatarStage.kt`, `res/raw/avatar_*.glsl` | Steps the engine on the render thread and puts the particles on the screen |

The engine, the forms and the objects use nothing of Android, so they are tested on a computer.

## Adding an avatar

1. Write an `object` that implements `AvatarForm`. Curve 0 is the spine, nose first. Add curves for
   limbs, fins or anything else.
2. In `grow`, give each particle its place along a curve: an offset, the way its surface faces, a
   colour and a `Kind`. Use `Kind.GILL` for the part that should carry the voice.
3. In `pose`, place the points of every curve. Use `rig.bendYaw` and `rig.bendPitch` along the spine
   and `rig.reach` for limbs. That is how the body follows its head, and how hands find an object.
4. List what it can do in `abilities`. Settings shows a slider for each of those and no others.
5. Add it to `AvatarForms.ALL`.
6. Add `hv_avatar_<id>_name` and `hv_avatar_<id>_about` to the three `strings.xml` files.

Then run `./gradlew :app:testDebugUnitTest --tests 'com.hermesvox.avatar.*'` from `android/`.
`AvatarFormsTest` takes every listed form through every mood and every object.

Look at it on a phone in both themes. The debug harness can hold it in one state:

```
adb shell am start -f 0x20000000 -n com.hermesvox/com.hermesvox.DebugHarnessActivity \
  --es avatar axolotl --es being thinking --es being_tool web_search --es avatar_work play
```

## Rules for a form

- No persona. It has no name of its own beyond the animal or thing it is.
- It is made of particles and has depth. It is not a drawing or a mascot.
- Reduced motion holds it still. The app takes care of that, so do not work around it.
- It has to hold 60 fps on the reference phone. On the Pixel 7 the axolotl takes about 10 ms a frame
  (95th percentile up to 13 ms) in a build without debugging.
