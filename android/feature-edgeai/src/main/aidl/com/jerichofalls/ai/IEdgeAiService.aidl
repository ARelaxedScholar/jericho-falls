package com.jerichofalls.ai;

/**
 * Bound AIDL contract between the lean base APK (`com.jerichofalls.app`) and
 * the standalone free Tier 2 companion APK (`com.jerichofalls.ai`).
 *
 * Keeps all executable Sherpa-ONNX / LiteRT `.so` runtimes out of the < 5 MB
 * base APK (`SPEC.md` §1, §5.7).
 */
interface IEdgeAiService {
    /** Returns installed model weight IDs verified via SHA-256. */
    List<String> listInstalledWeights();

    /**
     * Request a single-turn or multi-turn PEQ delta JSON string from the local
     * LiteRT-LM model (e.g., Qwen3-0.6B) for a natural-language prompt.
     */
    String proposePeqDeltaJson(String userPrompt, String currentCurveJson);

    /**
     * Start passive listening (wake word / scene classification) strictly on
     * the phone's `TYPE_BUILTIN_MIC` (never Bluetooth SCO/HFP).
     */
    boolean startBuiltinMicListener(String wakePhrase);

    /** Stop passive built-in microphone listening and release the mic immediately. */
    void stopBuiltinMicListener();
}
