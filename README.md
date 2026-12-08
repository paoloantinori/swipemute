# SwipeMute

Android app that mutes your microphone in meetings when you swipe the volume down on your Bluetooth earbuds, and unmutes it when you swipe up. Work in progress; licensed under GPL-3.0-or-later.

<p>
  <img src="docs/screenshots/main.png" width="300" alt="SwipeMute's main screen: the microphone state, waiting for a call, and the switches for listening, the floating bubble and the meeting's mute button">
  <img src="docs/screenshots/guide.png" width="300" alt="The swipe guide and the recent activity log">
</p>

## How a swipe mutes you

A swipe down on the earbuds during a call mutes you, a swipe up unmutes you, and tapping the floating bubble switches between the two. SwipeMute mutes you in one of two ways.

### In-app mute: supported meeting apps only

SwipeMute presses the meeting app's own microphone button through its accessibility service, as if you had tapped it. The meeting app shows you as muted, to you and to everyone else in the meeting.

- Supported apps: Google Meet and Microsoft Teams, in English.
- The button must be on screen: the meeting is in front, the phone is unlocked and the meeting shows its controls.
- The accessibility service must be turned on (see Setup).

### System mute: every app

When the in-app mute cannot be used, SwipeMute turns on the phone's system microphone mute. This works with any meeting or call app, so nobody hears you. The meeting app does not know about it: it keeps showing you as unmuted, to you and to the others.

| | In-app mute | System mute |
|---|---|---|
| Apps | Supported meeting apps only (list below) | Any meeting or call app |
| The meeting shows you as muted | Yes, to you and to the others | No, it keeps showing you as unmuted |
| Others hear you | No | No |
| Needs | Accessibility service on, meeting button on screen | Nothing extra |
| Used | Whenever the meeting's button can be reached | In every other case |

Supported apps for the in-app mute:

| App | Package | Button labels checked |
|---|---|---|
| Google Meet | `com.google.android.apps.tachyon` | English |
| Microsoft Teams | `com.microsoft.teams` | English |

The list lives in `app/src/main/res/raw/meeting_apps.txt`.

Meet hides its controls a few seconds after you last touch the screen, and its microphone button disappears with them. So with the phone lying still during a meeting, the system mute is the normal case. SwipeMute deliberately does not tap the screen on its own to bring the controls back.

An unmute always lifts every mute SwipeMute set. If the meeting's own mute cannot be reached (phone locked, meeting not on screen), SwipeMute shows a "still muted in the meeting" notification and lifts the mute as soon as the meeting's call screen is back. At the end of a call SwipeMute lifts its own mutes.

## Requirements

- Android 12 or later.
- Bluetooth earbuds that change the call volume when you swipe on them. Tested with Huawei FreeBuds Pro 4 on a realme phone with Android 16.

## Install

Download the APK from the [latest release](https://github.com/paoloantinori/swipemute/releases/latest) and open it on the phone, or install it with `adb install`. Each release also lists the APK's SHA-256 checksum.

Releases are signed with this certificate. To check an APK, run `apksigner verify --print-certs` on it and look for this line:

```
Signer #1 certificate SHA-256 digest: 1ae994f3b15d430a71573b2b3555b59c3620d6075a622118bd943030cd29a35d
```

Android installs an update only if it carries the same signature as the installed app. A build you made yourself is signed with your own debug key, so uninstall it before installing a release, and the other way round.

## Build from source

Build with JDK 21 and the Android SDK:

```sh
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

`./gradlew testDebugUnitTest` runs the unit tests. The libraries the app uses and their licenses are in [THIRD_PARTY_LICENSES.md](THIRD_PARTY_LICENSES.md).

## Setup

SwipeMute asks for each permission when you turn on the feature that needs it:

- Nearby devices, when you turn on "Listen for gestures": required, SwipeMute cannot follow the call without it. Notifications are asked at the same time, for the listening notification and the "still muted in the meeting" notice.
- Display over other apps, when you turn on the floating bubble: optional. Without it the microphone state shows only in the notification.
- The accessibility service "SwipeMute: meeting mute button", from accessibility settings: optional. Without it SwipeMute always uses the system mute, and the meeting keeps showing you as unmuted.

## Privacy

- SwipeMute has no internet permission and no network code: nothing leaves the phone.
- Its activity log stays in the app's private storage and holds only times, volume values, call states and mute results, never what is on screen.
- Backup and device transfer are off for its data.
- The accessibility service skips keyboards and system windows and looks only for the meeting app's microphone button. Nothing it reads is stored.

## Known limits

- The earbud swipe and the phone's volume keys reach Android as the same volume change, so SwipeMute tells them apart as follows:
  - With the screen on and the accessibility service on, SwipeMute sees the key press and ignores the change.
  - With the screen off and the call on the earbuds, Android does not show the key to the service, so a press of volume down mutes you and volume up unmutes you, as a swipe would. The same happens with the screen on when the accessibility service is off.
  - With the call on the phone's speaker or earpiece, no volume change counts as a swipe, so the keys never change the mute.

  Huawei earbuds do tell a swipe from a key on their own private channel, but SwipeMute stays with the standard Bluetooth volume so it works with any earbuds.
- A swipe that cannot move the call volume is not seen: a swipe down with the volume already at its lowest, or up at its highest, changes nothing in Android, so SwipeMute gets no signal. Keep the call volume off the ends.
- In the first minutes after the phone restarts, Android can deliver the volume changes late, because it is still busy with the start-up backlog: in one test, three minutes after a restart, swipes went unanswered for about a minute and a half and arrived after the call had ended. Half an hour after the restart the same sequence worked in real time. A late change is also judged by where the call's audio is when it arrives, not when it happened.
- Android does not say which app changed the volume. Another app installed on the phone can step the call volume during a meeting with earbuds in, and SwipeMute takes that for a swipe and mutes or unmutes you, pressing the meeting's own button when it can. Install only apps you trust; any app can already switch the phone's system microphone mute without SwipeMute.
- Single press, double tap and the other press gestures cannot be used. During a call the FreeBuds Pro 4 send single press and double tap as "hang up" to the phone's call system, and the other presses send nothing to Android.
- Meeting labels are checked in English only; with other languages SwipeMute uses the system mute.
