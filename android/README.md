# ComfyUI Remote

An Android front end for a ComfyUI server on your network, similar to Comfy Portal on iOS.
You pick a picture, type a prompt, choose a server, tap Submit, and see the result in the app.

## Build

1. Open this folder in Android Studio (File → Open) and let Gradle sync.
2. Run the `app` configuration on your phone. The minimum Android version is 10 (API 29).

## Set up ComfyUI

1. Start ComfyUI with `--listen` so other devices can reach it, e.g. `python main.py --listen`.
   The desktop app has a matching "listen" option in its server settings.
2. In ComfyUI, open the workflow you want and choose **Workflow → Export (API)**.
   Copy that `.json` file to your phone.

## Set up the app

Open **Settings** (gear icon):

- **Servers.** Tap **Add server** and enter a name (optional) and an address like
  `192.168.1.50:8188`. Use `https://…` if the server is behind a reverse proxy.
  You can add as many servers as you like, and test, edit or delete each one.
  To switch servers, use the **Server** dropdown on the main screen.
- **Workflow.** Import the API-format JSON. The app guesses which node receives the
  picture (the first Load Image node) and which receives the prompt (it follows the
  sampler's "positive" input back to the text encoder). You can change either one.
  Set the picture node to "No picture" for text-to-image workflows.
- **Random seed each run.** Gives every `seed` and `noise_seed` input a new value.

## How it works

- Pictures are resized so they're at most 1000 px tall (EXIF rotation is applied),
  then uploaded with `POST /upload/image`.
- The workflow is queued with `POST /prompt`. Progress comes over the `/ws` WebSocket,
  and the app checks `/history/{id}` until the run finishes.
- Results come from `/view`. **Save** stores the server's original file in
  Pictures/ComfyUI Remote.
- **Redo** goes back to the edit screen and keeps the picture and prompt.
  **Run again** resubmits straight away (with a new seed, if that's on).
- **Cancel** removes the job from the queue, or interrupts it if it's already running.
- You can also share a photo into the app from Photos or Gallery.
