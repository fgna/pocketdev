# Local models

**Local models** in the menu runs AI models on the phone itself. They need no server and no internet. They only answer questions: they cannot read projects, run commands or use tools. For Claude Code, Codex and similar programs on a server, see [Servers and agents](servers-and-agents.md).

## Add a model

1. Download a model in GGUF format with the browser, for example from Hugging Face. PocketDev never downloads one itself.
2. Tap **Add model** and choose the file. It stays where it is and is not copied, so no additional storage is needed.
3. Give it a name. Several models can be added; the selected one answers.

Models that follow instructions ("Instruct" or "Chat") with 4-bit quantization (`Q4_0` or `Q4_K_M`) and 0.5 to 2 billion parameters are a good start. Other models only continue the text.

**Remove** deletes only the entry in PocketDev, never the file.

## Ask

The first question loads the model. **Stop** ends loading or answering. Every question starts a new conversation, and answers are not saved. The memory is released five minutes after the last answer. Android may end a running answer when PocketDev is in the background.

Small models often make mistakes. Check their answers.

## Requirements

- A phone with a 64-bit ARM processor
- Free memory of about the file size plus 10 % and 300 MB. PocketDev checks this before loading and says how much is missing.
- A file stored on the phone. Files that exist only in a cloud storage app must be downloaded first.

## Safety

The model runs in a separate, isolated Android process without network, permissions or access to data of PocketDev. It receives only the opened model file and the question. If it crashes or needs too much memory, SSH sessions and transfers are not affected. There is no fallback to an online service.

## Development

The runtime is [llama.cpp](https://github.com/ggml-org/llama.cpp), compiled from the sources in `app/src/main/cpp/llama`. Gradle installs the required NDK and CMake if the SDK licenses are accepted; the first build takes some minutes longer. To update it, check out the wanted commit of llama.cpp and run `scripts/update-llama.sh <checkout>`.

The unit tests compile the same engine for the development computer and run it with a tiny model. They are skipped without a C++ compiler and CMake. To try real models, put GGUF files into a folder and run:

```bash
POCKETDEV_MODELS=/path/to/models ./gradlew testDebugUnitTest --tests '*LlamaEngineTest'
```
