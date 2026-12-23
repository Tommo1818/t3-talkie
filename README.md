# Sidetone

**Go outside. Bring the problem with you.**

Talk to your [T3 Code](https://t3.codes) threads through your headphones, with your phone in your pocket.

Sidetone follows the threads you choose. It speaks short updates over your music, asks you an agent's questions as soon as they come up, and passes on what you say back. Or it stays silent and sends you notifications instead.

You could leave your agents alone for half an hour. They would be fine. You would not. Sidetone lets you take a healthy walk in nature while remaining, in every way that matters, at your desk.

> Sidetone is unofficial. It is not made, endorsed or supported by T3 Tools.

**Status:** early. The connection to T3 and the conversation are tested against a real server. Headphone behaviour varies between phones, so please report what you find.

<p>
<img src="docs/connect.png" width="250" alt="Signing in to T3">
<img src="docs/setup.png" width="250" alt="Choosing threads to follow">
<img src="docs/walk.png" width="250" alt="Answering a question on a walk">
</p>

## What you need

- A 64-bit Android phone with Android 12 or newer
- T3 Code 0.1.17 or newer, reachable over HTTPS. [T3 Connect](https://github.com/pingdotgg/t3code/blob/main/docs/user/remote-access.md) does this for you, and so does Tailscale HTTPS
- Any headphones, or just the phone's speaker. If your headphones have no microphone, Sidetone uses the phone's. If they disconnect mid-walk, it stays quiet until they're back or you press **Talk**

There is nothing to install on your server and no API key to get.

## Set up

1. Install the APK from [Releases](../../releases).
2. On the computer that runs T3, run `t3 mcp url`. Put that address into Sidetone.
3. Sign in and approve Sidetone in the browser. To talk to threads that run with full access, choose **Full access**. With **Read only**, Sidetone can't reply or write its own updates.
4. Choose the threads to follow, then use **Test my headphones** to check the sound and microphone.
5. Press **Start walk** and lock your phone.

## How it reaches you

Choose under **Tell me with**. **Talk** works in all three.

| Setting | What happens |
| --- | --- |
| Voice | It speaks updates and questions over your music |
| Both | It speaks, and leaves a notification. During a call you only get the notification |
| Notifications | It stays silent. You get a notification when an agent needs you or has news |

- **Answering by hand:** questions have buttons for up to three options, or **Type** for your own words. You can reply to an update too. What you tap or type is sent as it is, without being read back.
- **Status bar:** on Android 16 and newer, a walk can show as a Live Update, with a chip such as "2 busy" or "Reply?". Your phone decides whether to show it, and you can turn it off in Android's notification settings.
- **Buzzes:** three long means an agent needs you, two short means one finished.
- **Quick Settings:** add the Sidetone tile to start and stop a walk without opening the app.

The option buttons work on a locked phone, and so does **Talk**. Typing needs it unlocked. To hide questions on the lock screen, use Android's own setting for sensitive notifications.

## How to talk to it

| When | What to do |
| --- | --- |
| It asks a question | Answer after the tone. It listens for about 8 seconds |
| You missed the question | Press play/pause on your headphones and answer. It also reminds you at the next roundup |
| It just spoke | Press play/pause within 15 seconds to reply |
| It's still talking | Press to cut in |
| Any time | Hold the headphone button, once Sidetone is your phone's digital assistant. Or press **Talk** in the notification |

You can answer a question with an option ("the second one"), in your own words, or with a question of your own ("what's the difference?"). Anything that deletes, pushes, merges, deploys or costs money is read back first, and only sent if you say yes.

Permission prompts can't be approved by voice. Sidetone tells you about them, and you approve them in T3.

## Is this good for me?

Unclear. The app counts how many times you check in on each walk and has opinions about it. You can turn off **Dry remarks**. You can also turn off the app and hear a bird.

Joking aside: if you're finding it hard to stop, or it's hurting your sleep, your work or the people around you, take a real break and talk to someone you trust.

## How it works

```
your threads ── T3's MCP server ── Sidetone ── Android speech ── headphones
                      │
                 host thread
```

- **Connection:** Sidetone signs in to T3's own [MCP endpoint for outside apps](https://github.com/pingdotgg/t3code/blob/main/docs/user/outside-agents.md).
- **Host thread:** a small model in a thread called "Sidetone host" turns updates into speech, and your speech into messages. It runs on your T3 and uses your existing subscription. You can choose the model.
- **Listening:** Android's own speech recognition.
- **Talking:** [Supertonic 3](https://huggingface.co/Supertone/supertonic-3), a natural voice that runs on your phone. The app downloads it once (145 MB). Until then it uses Android's basic voice.

## Privacy and safety

- Sidetone talks only to your T3 server, plus Hugging Face once if you download the natural voice. It has no analytics and no server of its own.
- Speech is recognised on the phone when it supports that. Otherwise Android's speech service handles it, which may use the internet.
- Your sign-in is encrypted with a key held in the phone's keystore. T3 ends it after 30 days, and you can revoke it in **Settings → Sharing & access**.
- Only what you say can send a message to a thread. Text written by an agent never can.
- The microphone is open only after a tone or a press, never all the time.

## Build it

You need JDK 17 and the Android SDK (platform 35).

```sh
./gradlew testDebugUnitTest assembleDebug
```

To test against a real T3 server, start a separate one so your own threads aren't touched:

```sh
t3 serve --base-dir /tmp/t3-test --port 47831
export SIDETONE_LIVE_ORIGIN=http://127.0.0.1:47831
export SIDETONE_LIVE_CODE=$(t3 auth pairing create --base-dir /tmp/t3-test --json | jq -r .credential)
./gradlew testDebugUnitTest --tests '*LiveTest'
```

## Licence

Sidetone's own code is [MIT](LICENSE). The app also includes or downloads:

- [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx), which runs the voice (Apache 2.0, with its own bundled components)
- [Supertonic 3](https://huggingface.co/Supertone/supertonic-3), the voice itself (OpenRAIL-M, which has rules on how it may be used)
