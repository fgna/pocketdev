# Video

Makes the English video about PocketDev: portrait for phones, about 80 seconds. The app in it is the real one with sample data; the sequences are re-enacted. Nothing here belongs to the app or its tests, and the finished video is not in the repository. In the README of the project, the picture `docs/assets/video.webp` opens it. The video itself is a GitHub attachment: upload a new version with `gh pr comment NUMBER --attach FILE` and put the new address there. A picture with a link also works in the GitHub app, which has no player for a bare address.

```bash
pip install kokoro-onnx==0.7.0 soundfile scipy   # in a virtual environment
npm install playwright && npx playwright install chromium   # in this folder
bash video/shots.sh   # pictures of the app, about two minutes
bash video/make.sh    # voice, music and film: video/build/pocketdev-en.mp4
```

It also needs `ffmpeg`, the font Inter and what a build of the app needs.

| File | Content |
|---|---|
| `script.json` | What is said in each scene. The length of the sound sets the timing of the pictures. |
| `VideoShots.kt` | The screens of the app and their sample data. If the interface changes, adjust them here. |
| `film.html` | The scenes, captions and taps for every moment of the film. |
| `film.js` | Records the film. For a quick look at some seconds, run `node ../film.js still 3.5 20` in `video/build`. |
| `poster.js` | The picture for the README: `node ../poster.js ../../docs/assets/video.webp` in `video/build`. |
| `voice.py`, `music.py` | The voice, and the quiet music with the clicks. |

## Sources

- Voice: [Kokoro-82M](https://huggingface.co/hexgrad/Kokoro-82M), voice `af_heart`, Apache License 2.0, run with [kokoro-onnx](https://github.com/thewh1teagle/kokoro-onnx). It is a synthetic voice, and the end of the film says so.
- Music, clicks and drawings: made by the files in this folder. No other material is used.
- Font: Inter, SIL Open Font License 1.1.
