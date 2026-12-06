# Integration guide — stage 8 (delivery intake and validation)

**Audience:** the Gitana AI agent that owns the host application.
**Scope:** every file that the Build Branch module needs outside `bbranch/`.

This stage takes the answer of a text agent in, checks it against the frozen contract and
shows the operator what is wrong with it.

**The host application has to do almost nothing new.** The integration of stage 6 applies
unchanged. There is **one** new edit, and it is the share target of Android (decision D1
of the addendum).

---

## 1. What changed outside `bbranch/`

| File | What it does |
|---|---|
| `bbranch/src/main/kotlin/com/inscopexlabs/gitana/bbranch/delivery/Envelope.kt` | The reader of the envelope of a delivery |
| `bbranch/src/main/kotlin/com/inscopexlabs/gitana/bbranch/delivery/DeliveryPipeline.kt` | The six stages of the check |
| `bbranch/src/main/kotlin/com/inscopexlabs/gitana/bbranch/delivery/DeliveryRejection.kt` | The error model of the addendum |
| `bbranch/src/main/kotlin/com/inscopexlabs/gitana/bbranch/delivery/CorrectionPromptBuilder.kt` | The copy-ready message that fixes a refusal |
| `bbranch/src/main/kotlin/com/inscopexlabs/gitana/bbranch/delivery/DeliveryIntakeSection.kt` | The intake: paste, choose a file, the length indicator, the checklist of the files, the preview |
| `bbranch/src/main/kotlin/com/inscopexlabs/gitana/bbranch/delivery/SharedDeliveryText.kt` | The reading of a shared text |
| `bbranch/src/main/kotlin/com/inscopexlabs/gitana/bbranch/ui/BuildBranchClipboardReader.kt` | The clipboard, read as plain text |

---

## 2. The one new edit: the share target

The module declares **no component of its own**, so the host application owns the intent
filter that receives a shared text.

### `app/src/main/AndroidManifest.xml`

Add the filter to the activity that hosts the Build Branch screen:

```xml
<activity
    android:name=".ui.MainActivity"
    android:exported="true">
    <intent-filter>
        <action android:name="android.intent.action.SEND" />
        <category android:name="android.intent.category.DEFAULT" />
        <data android:mimeType="text/plain" />
    </intent-filter>
</activity>
```

### `app/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/ui/MainActivity.kt`

The activity reads the shared text and hands it to the navigation shell. The delivery
intake lives in the **guided setup ViewModel** (`TaskSetupViewModel.onDeliveryTextChanged`),
not in `BuildBranchViewModel`, so the shell, not the activity, delivers the text to it:

```kotlin
import com.inscopexlabs.gitana.bbranch.delivery.SharedDeliveryText

private var sharedDeliveryText by mutableStateOf<String?>(null)

// inside onCreate (a recreated activity must not deliver the same share twice):
if (savedInstanceState == null) {
    sharedDeliveryText = SharedDeliveryText.readFrom(intent)
}

// inside setContent, on BridgeNavHost:
sharedDeliveryText = sharedDeliveryText,
onSharedDeliveryTextConsumed = { sharedDeliveryText = null },

// a share that arrives while the app is open:
override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    SharedDeliveryText.readFrom(intent)?.let { sharedDeliveryText = it }
}
```

The activity also needs `android:launchMode="singleTop"` so that `onNewIntent` is called.
`BridgeNavHost` then opens the wizard on the draft that is already open (so the live task
is kept) and puts the text into the delivery intake.

> The text is **data and never an instruction**. The module never executes it and never
> treats it as a command.

---

## 3. The three ways of handing a delivery in

| Way | What the operator does |
|---|---|
| Paste from clipboard | The button in the intake reads the clipboard and puts the text into the same field. |
| Choose file | The file picker of Android reads a text file into the same field. |
| Share target | The host application hands the shared text to the module, which puts it into the same field. |

Every way ends in **one** text field, so the check always sees the same thing.

---

## 4. The six stages of the check

The check is a **dry run**: it reads, it never writes, and nothing reaches the branch until
the operator presses **Commit to branch**.

| Stage | What it checks | The refusal when it fails |
|---|---|---|
| 1 | the markers, the header, the manifest and the end marker | `REJECTED_MALFORMED` |
| 2 | the task id, the execution id, the quoted digest, the required files, the absence of extras | `REJECTED_CONTRACT_MISMATCH` |
| 3 | the safety of the paths, the approved write paths and the denied paths | `REJECTED_PATH_UNSAFE` |
| 4 | the cap of every file and the cap of the delivery | `REJECTED_TOO_LARGE` |
| 5 | the hashes and the sizes that the envelope declares | `REJECTED_HASH_MISMATCH` |
| 6 | the validator of the media type of every file | `REJECTED_VALIDATION_FAILED` |

A hash and a size that the envelope does **not** declare are computed and recorded,
because a text only agent cannot compute them (decision D3).

Every refusal carries a stable code, the component, the operation, the retry decision, a
correlation id and a plain message. The code is shown under a details line, the message is
not.

**One failing file never hides the others**: every file is checked and every file gets its
own row with the reason and the line.

---

## 5. The correction prompt

The button **Build the correction prompt** turns the refusals into a copy-ready message
for the agent:

```
The delivery was refused. Here is what has to change:

Remove outputs/result.md (not declared).
Add config/hello.yaml.

Reply with the envelope only, and keep the same contract digest <the digest>.
```

---

## 6. What the operator sees

The review step of the wizard now carries the intake:

- the text field with the length indicator and the warning for a very long answer;
- **Paste from clipboard**, **Choose file** and **Check the delivery**;
- the result: the checklist of the files with the state, the reason and the line;
- **Preview**, which shows the file tree and the contents without writing anything;
- **Build the correction prompt**;
- **Commit to branch**, which is only enabled when the delivery passed every check.

The **Commit to branch** action of this stage reports that the commit itself arrives with
the last stage of the addendum, which writes the files in one atomic commit. It does not
pretend that the branch was written.

---

## 7. Verification

```bash
./gradlew :bbranch:assembleDebug
./gradlew :bbranch:testDebugUnitTest
./gradlew :app:assembleDebug
```

The module carries **226 unit tests**, all green, among them the 21 new tests of the
delivery: every stage, every refusal, the correction prompt and the round trip of the
envelope.

The manual demonstration is described in [../poc-runbook.md](../poc-runbook.md).
