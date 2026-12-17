# ComfyUI Remote

A mobile front end for your own [ComfyUI](https://github.com/comfyanonymous/ComfyUI) servers,
with native apps for Android and iOS that work the same way.

Pick a picture, type a prompt, choose which server to run it on, and tap **Submit**.
The result shows up in the app, where you can save it, run it again, or go back and change
the picture or prompt.

| Folder | Platform | Built with |
| --- | --- | --- |
| [`android/`](android) | Android 10+ | Kotlin, Jetpack Compose (Android Studio) |
| [`ios/`](ios) | iOS / iPadOS 17+ | Swift, SwiftUI (Xcode 16+) |

## Features

- **Multiple servers**: add as many ComfyUI machines as you like and pick one from a
  dropdown on the main screen. Each server has a connection test that shows the
  ComfyUI version and GPU.
- **Any workflow**: import a workflow exported with **Workflow → Export (API)**. The app
  finds the Load Image node and the positive-prompt node on its own, and you can change
  them. Text-to-image workflows (no picture) work too.
- Pictures are resized so they're at most **1000 px tall**, with photo rotation applied.
- Live progress over ComfyUI's WebSocket, showing which node is running and the sampler's
  progress bar.
- **Redo** keeps your picture and prompt so you can tweak them. **Run Again** uses a new
  random seed. **Cancel** removes the job from the queue or interrupts it.
- Save results to the gallery or Photos, in the server's original format.

## Server setup

1. Start ComfyUI so it accepts connections from your network: `python main.py --listen`
   (the desktop app has a matching option in its server settings).
2. In ComfyUI, open the workflow you want and choose **Workflow → Export (API)**.
   Copy the `.json` file to your phone.
3. In the app, open **Settings**, add your server (e.g. `192.168.1.50:8188`), and import
   the workflow.

See each folder's README for build steps.

## How it talks to ComfyUI

`POST /upload/image` → `POST /prompt` → progress on `/ws` → poll `/history/{id}` →
download from `/view`. Cancel uses `POST /queue` (delete) and `POST /interrupt`.

## License

MIT. See [LICENSE](LICENSE).
