package dev.nxnative.android;

import android.app.GameManager;
import android.app.GameState;
import android.content.Context;
import android.os.Build;

/**
 * Android's game state (GameManager.setGameState, API 33; the app is a game: appCategory="game"): "loading" from the host's start until its first frame
 * (GameActivity.tail), then gameplay. While a game says it is loading, the system's power policy may raise the CPU clocks for it (AOSP's GameManagerService turns on
 * the power HAL's GAME_LOADING mode, where the phone's HAL has it), which is what the start's work needs: the modules' load, the shader library and the first pipelines.
 * Never fails a start: a phone without the service, or one that refuses the call, is left alone.
 */
final class GameLoad {
    private GameLoad() {}

    static void state(Context c, boolean loading) {
        if (Build.VERSION.SDK_INT < 33) return;   // GameState is API 33 (an experimental -PnxMinSdk=31 build runs on Android 12)
        try {
            GameManager gm = c.getSystemService(GameManager.class);
            if (gm != null) gm.setGameState(new GameState(loading, loading ? GameState.MODE_NONE : GameState.MODE_GAMEPLAY_INTERRUPTIBLE));
        } catch (RuntimeException e) { /* the platform's choice: nothing to do */ }
    }
}
