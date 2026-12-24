# T3 Talkie

**Do something else. Bring the problem with you.**

Talk to your [T3 Code](https://t3.codes) threads through your headphones or car, while you do the housework, drive, cook, exercise or go outside.

T3 Talkie follows the threads you choose. It speaks short updates over your music, asks you an agent's questions as soon as they come up, and passes on what you say back. Or it stays silent and sends you notifications instead.

You could leave your agents alone for half an hour. They would be fine. You would not. T3 Talkie lets you get on with your life while remaining, in every way that matters, at your desk.

> T3 Talkie is unofficial. It is not made, endorsed or supported by T3 Tools.

**Status:** early. The connection to T3 and the conversation are tested against a real server. Headphone behaviour varies between phones, so please report what you find.

<p>
<img src="docs/connect.png" width="250" alt="Signing in to T3">
<img src="docs/setup.png" width="250" alt="Choosing threads to follow">
<img src="docs/talk.png" width="250" alt="Answering a question">
<img src="docs/thread.png" width="250" alt="Reading and replying to one thread">
<img src="docs/recap.png" width="250" alt="What happened while it was on">
</p>

## What you need

- A 64-bit Android phone with Android 12 or newer
- T3 Code 0.1.17 or newer, reachable over HTTPS. [T3 Connect](https://github.com/pingdotgg/t3code/blob/main/docs/user/remote-access.md) does this for you, and so does Tailscale HTTPS
- Any headphones, or just the phone's speaker. If your headphones have no microphone, T3 Talkie uses the phone's. If they disconnect while it's on, it stays quiet until they're back or you press **Talk**

There is nothing to install on your server and no API key to get.

## Set up

1. Install the APK from [Releases](../../releases).
2. On the computer that runs T3, run `t3 mcp url`. Put that address into T3 Talkie.
3. Sign in and approve T3 Talkie in the browser. To talk to threads that run with full access, choose **Full access**. With **Read only**, T3 Talkie can't reply or write its own updates.
4. Choose the threads to follow, then use **Test my headphones** to check the sound and microphone.
5. Press **Start** and lock your phone.

The voice, roundups, colours and everything else are behind the settings button.

## How it reaches you

Choose under **Tell me with**. **Talk** works in all three.

| Setting | What happens |
| --- | --- |
| Voice | It speaks updates and questions over your music |
| Both | It speaks, and leaves a notification. During a call you only get the notification |
| Notifications | It never speaks. You get a notification when an agent needs you or has news. If you press **Talk**, a tone tells you it's listening, and it replies in writing |

- **Answering by hand:** questions have buttons for up to three options, or type your own words. When three options leave no room for a typing button, the third moves into **Other**. What you tap or type is sent as it is, without being read back.
- **Typing to a thread:** while it's on, use the box at the bottom of the app to answer a question or message any thread you follow. From notifications, **Reply** answers an update, and **Message** on T3 Talkie's own notification writes to the thread with the latest news. A thread that's waiting for an answer can't take other messages until it gets one.
- **Status bar:** on Android 16 and newer, T3 Talkie can show as a Live Update, with a chip such as "2 busy" or "Reply?". Your phone decides whether to show it, and you can turn it off in Android's notification settings.
- **Buzzes:** three long means an agent needs you, two short means one finished.
- **Quick Settings:** add the T3 Talkie tile to turn it on and off without opening the app.

The option buttons work on a locked phone, and so does **Talk**. Typing needs it unlocked. To hide questions on the lock screen, use Android's own setting for sensitive notifications.

## More than answering

| Say | What happens |
| --- | --- |
| "Start a thread in Shop to fix the login" | It reads the task back, and starts it if you say yes. You follow the new thread straight away |
| "Stop what the website thread is doing" | It asks, then stops that agent. The thread keeps its work |
| "Follow the database thread too" | You hear about it from now on |
| "Leave the website alone" | You stop hearing about it, and its agent carries on |

| "What did it change?" | It reads back through the thread, including files changed and commands run, and tells you |
| "Read me the whole thing" | It reads the agent's latest message in full. Press to stop |
| "Let me ramble" | You think out loud for as long as you like. See below |
| "Catch me up" | It sums up every thread that has moved since last time, in about two minutes |
| "Say that again", "Never mind" | It repeats itself, or stops listening |

You can do most of this by hand too. **Threads** on the main screen changes who you follow, and the arrow beside a thread opens its messages, where you can read back, reply or stop its agent. That works while it's off as well.

New threads use the project's default model in T3, or the last one you used if it has none.

### Rambling

Press **Ramble**, or say it, and talk for up to 15 minutes. Pauses of up to 12 seconds are fine. Press the button when you're done. T3 Talkie turns it into a brief, tells you the short version, and sends it to a thread or starts a new one if you say yes. The agent gets your original words under the brief. If anything goes wrong, the words are kept in the app.

### If you lose signal

What you say, type or tap is kept and sent when T3 is back, once. Anything it hadn't understood yet, it checks with you first. A message that has waited more than 12 hours isn't sent.

### While it's off

Under **While it's off** in settings you can turn on:

- **Notify me when it's off:** checks the threads you follow about every 15 minutes, the shortest Android allows, and notifies you if one needs you or has finished.
- **Morning catch-up:** a notification at 7, 8 or 9 if there's news. Tap it to hear the summary.

If Android closes T3 Talkie while it's on, a notification says so and the recap is kept.

### Driving

Set it up before you set off, choose **Voice**, and answer by talking, not tapping. Follow the law where you are, and leave anything that needs thought until you've parked.

### Watch and car

Questions and updates appear on a Wear OS watch, where you can pick an option, dictate a reply or press **Talk**. There is no separate watch app. Android Auto can read them out and take a spoken reply. Because T3 Talkie isn't from Google Play, turn on **Unknown sources** in Android Auto's developer settings first.

When you turn it off, the app shows what needs you, what finished and what you sent.

## Colours

T3 Talkie takes its colours from your wallpaper. Under **Colours** you can choose Amber, Moss, Sky or Heather instead, and under **Theme** you can keep it light or dark whatever your phone does.

## How to talk to it

| When | What to do |
| --- | --- |
| It asks a question | Answer after the tone. It listens for about 8 seconds |
| You missed the question | Press play/pause on your headphones and answer. It also reminds you at the next roundup |
| It just spoke | Press play/pause within 15 seconds to reply |
| It's still talking | Press to cut in |
| You've finished talking | Press to send it straight away, or just stop. It waits 2.5 seconds, or longer if you choose |
| Any time | Hold the headphone button, once T3 Talkie is your phone's digital assistant. Or press **Talk** in the notification |

You can answer a question with an option ("the second one"), in your own words, or with a question of your own ("what's the difference?"). Anything that deletes, pushes, merges, deploys or costs money is read back first, and only sent if you say yes. You can also ask for a change: "yes, but don't touch the tests".

Permission prompts can't be approved by voice, because a misheard yes could do real damage. T3 Talkie tells you about them, and **Open in T3** takes you to the right thread.

## Is this good for me?

Unclear. The app counts how many times you check in each time and has opinions about it. You can turn off **Dry remarks**. You can also turn off the app and hear yourself think.

Joking aside: if you're finding it hard to stop, or it's hurting your sleep, your work or the people around you, take a real break and talk to someone you trust.

## How it works

```
your threads ── T3's MCP server ── T3 Talkie ── Android speech ── headphones
                      │
                 host thread
```

- **Connection:** T3 Talkie signs in to T3's own [MCP endpoint for outside apps](https://github.com/pingdotgg/t3code/blob/main/docs/user/outside-agents.md).
- **Host thread:** a small model in a thread called "T3 Talkie host" turns updates into speech, and your speech into messages. It runs on your T3 and uses your existing subscription. You can choose the model.
- **Listening:** Android's own speech recognition. A small model on your phone, [Silero VAD](https://github.com/snakers4/silero-vad), tells your voice from wind and traffic.
- **Talking:** [Supertonic 3](https://huggingface.co/Supertone/supertonic-3), a natural voice that runs on your phone. The app downloads it once (145 MB). Until then it uses Android's basic voice.

## Privacy and safety

- T3 Talkie talks only to your T3 server, plus Hugging Face once if you download the natural voice. It has no analytics and no server of its own.
- Speech is recognised on the phone when it supports that. Otherwise Android's speech service handles it, which may use the internet.
- Your sign-in is encrypted with a key held in the phone's keystore. T3 ends it after 30 days, and you can revoke it in **Settings → Sharing & access**.
- Only what you say, tap or type can send a message, or start or stop an agent. Text written by an agent never can.
- The microphone is open only after a tone or a press, never all the time.

## Build it

You need JDK 17 and the Android SDK (platform 37.2).

```sh
./gradlew testDebugUnitTest assembleDebug
```

To test against a real T3 server, start a separate one so your own threads aren't touched:

```sh
t3 serve --base-dir /tmp/t3-test --port 47831
export T3_TALKIE_LIVE_ORIGIN=http://127.0.0.1:47831
export T3_TALKIE_LIVE_CODE=$(t3 auth pairing create --base-dir /tmp/t3-test --json | jq -r .credential)
./gradlew testDebugUnitTest --tests '*LiveTest'
```

## Licence

T3 Talkie's own code is [MIT](LICENSE). The app also includes or downloads:

- [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx), which runs the voice (Apache 2.0, with its own bundled components)
- [Silero VAD](https://github.com/snakers4/silero-vad), which notices when you stop talking (MIT)
- [MaterialKolor](https://github.com/jordond/MaterialKolor), which works out the colour palettes (MIT)
- [Supertonic 3](https://huggingface.co/Supertone/supertonic-3), the voice itself (OpenRAIL-M, which has rules on how it may be used)
