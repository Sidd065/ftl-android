package dev.ftlport;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Properties;

/**
 * The game's data file and the logs outside the app's private storage, in
 * Android/data/<pkg>/files/Game Data and .../Logs. Other apps, a computer and
 * adb can read them there, and replace ftl.dat; it's the same idea as the
 * Files app on iOS.
 *
 * The game keeps reading game/ftl.dat. When the copy in Game Data is replaced,
 * the next start copies it in; when mods or an import change the game's own
 * file, it's copied out again. A state file keeps the sizes and times of both
 * from the last sync, so neither is copied without need.
 */
final class GameData {
    private static final String TAG = "FTLPort";
    private static final String DIR = "Game Data";
    private static final String NAME = "ftl.dat";
    private static final String STATE = "game-data.txt";
    private static final String K_OUT = "out", K_GAME = "game";

    private GameData() {}

    /** Game Data, on the shared storage when there is one. */
    static File dir(Context ctx) {
        File ext = ctx.getExternalFilesDir(null);
        return new File(ext != null ? ext : ctx.getFilesDir(), DIR);
    }

    static File file(Context ctx) {
        return new File(dir(ctx), NAME);
    }

    private static File gameFile(Context ctx) {
        return new File(Importer.gameDir(ctx), NAME);
    }

    private static File stateFile(Context ctx) {
        return new File(ctx.getFilesDir(), STATE);
    }

    /** A file's size and modification time, or null when it isn't there. */
    private static String stat(File f) {
        return f.isFile() ? f.length() + ":" + f.lastModified() : null;
    }

    /**
     * Before the game starts: picks up an ftl.dat another app put in Game Data,
     * or copies out one that mods or an import changed. Called from
     * GameActivity, on the thread that starts the game. Returns why an ftl.dat
     * from Game Data couldn't be used, or null.
     */
    static String prepare(Context ctx) {
        File ext = file(ctx), game = gameFile(ctx);
        if (!game.isFile()) return null;
        //noinspection ResultOfMethodCallIgnored
        dir(ctx).mkdirs();
        Properties state = loadState(ctx);
        String unusable = null;
        try {
            String out = stat(ext), own = stat(game);
            if (out == null) {
                copy(game, ext);
                Log.i(TAG, "game data: copied ftl.dat to " + ext);
            } else if (!out.equals(state.getProperty(K_OUT))) {
                // Another app replaced it: the game gets that one, set up as mods
                // applied here are (with Hyperspace when it has it), and the
                // original stays as the way back.
                try {
                    Mods.install(ctx, ext);
                    Log.i(TAG, "game data: using the ftl.dat from " + ext);
                } catch (IOException | RuntimeException e) {
                    // The game keeps its own. The state below still takes this file in,
                    // or every return to the game would start it over to try it again.
                    Log.e(TAG, "game data: couldn't use the ftl.dat from " + ext, e);
                    unusable = e.getMessage() != null ? e.getMessage() : e.toString();
                }
            } else if (!own.equals(state.getProperty(K_GAME))) {
                copy(game, ext);
                Log.i(TAG, "game data: copied the changed ftl.dat out");
            } else {
                return null;
            }
            saveState(ctx);
        } catch (IOException e) {
            Log.e(TAG, "game data: " + e.getMessage());
        }
        return unusable;
    }

    /**
     * Whether another app replaced the copy in Game Data since the last sync: the
     * game, if it runs, has the old data loaded.
     */
    static boolean replacedOutside(Context ctx) {
        String out = stat(file(ctx));
        return out != null && gameFile(ctx).isFile() && !out.equals(loadState(ctx).getProperty(K_OUT));
    }

    /**
     * Settings: the game's own ftl.dat again. With mods applied that's the one
     * they were built from, so they're turned off. Returns whether the game's
     * file changed, which the caller must restart for.
     */
    static boolean reset(Context ctx) throws IOException {
        File game = gameFile(ctx);
        if (!game.isFile()) throw new IOException(ctx.getString(R.string.set_data_missing));
        boolean changed = Mods.activeIndex(ctx) != null;
        if (changed) Mods.turnOff(ctx);  // the original ftl.dat back, and no overlay
        //noinspection ResultOfMethodCallIgnored
        dir(ctx).mkdirs();
        copy(game, file(ctx));
        saveState(ctx);
        return changed;
    }

    private static Properties loadState(Context ctx) {
        Properties p = new Properties();
        File f = stateFile(ctx);
        if (!f.isFile()) return p;
        try (InputStream in = new FileInputStream(f)) {
            p.load(in);
        } catch (IOException e) {
            Log.w(TAG, "game data: " + e.getMessage());
        }
        return p;
    }

    private static void saveState(Context ctx) throws IOException {
        String out = stat(file(ctx)), own = stat(gameFile(ctx));
        File f = stateFile(ctx);
        if (out == null && own == null) {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
            return;
        }
        Properties p = new Properties();
        if (out != null) p.setProperty(K_OUT, out);
        if (own != null) p.setProperty(K_GAME, own);
        try (FileOutputStream fs = new FileOutputStream(f)) {
            p.store(fs, null);
        }
    }

    /** Through a temporary file, so a half-written ftl.dat is never picked up. */
    static void copy(File from, File to) throws IOException {
        File parent = to.getParentFile();
        if (parent != null) //noinspection ResultOfMethodCallIgnored
            parent.mkdirs();
        File tmp = new File(to.getPath() + ".tmp");
        try (InputStream in = new FileInputStream(from); FileOutputStream out = new FileOutputStream(tmp)) {
            byte[] buf = new byte[1 << 20];
            for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
            out.getFD().sync();
        } catch (IOException e) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            throw e;
        }
        if (!tmp.renameTo(to)) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            throw new IOException("couldn't write " + to);
        }
    }
}
