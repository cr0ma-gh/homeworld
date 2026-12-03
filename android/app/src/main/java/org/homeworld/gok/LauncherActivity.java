package org.homeworld.gok;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.documentfile.provider.DocumentFile;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;

/**
 * First screen shown on launch. The game data is NOT bundled in the APK: the
 * player installs it themselves. This launcher checks whether the data is
 * already in place and, if not, asks the user to point at the folder on the
 * device that holds the Homeworld data files. The chosen files are copied into
 * the app's external files dir -- which is exactly where the native engine
 * looks (SDL_AndroidGetExternalStoragePath) -- and then the game is started.
 */
public class LauncherActivity extends Activity {

    private static final int REQ_PICK_DATA_DIR = 1;

    /** Data files the engine (HW_GAME_HOMEWORLD) reads, by their canonical
     *  on-device names. */
    private static final String[] DATA_FILES = {
        "Homeworld.big", "HW_Music.wxd", "HW_comp.vce", "Update.big",
    };
    /** Files the engine refuses to start without: utyGameSystemsPreInit()
     *  aborts when the music (HW_Music.wxd) or speech (HW_comp.vce) archive is
     *  missing, not only Homeworld.big. Only Update.big is optional. */
    private static final String[] REQUIRED_FILES = {
        "Homeworld.big", "HW_Music.wxd", "HW_comp.vce",
    };
    /** Suffix of the in-progress copy; renamed into place only once complete. */
    private static final String PARTIAL_SUFFIX = ".partial";

    /** TRUE while a copy runs (survives activity re-creation in this process).
     *  Only read/written on the main thread. */
    private static boolean copying = false;
    /** The instance currently in the foreground (main thread only), so a copy
     *  started by an instance that was re-created meanwhile reports to the one
     *  the user actually sees. */
    private static LauncherActivity visible = null;
    /** Error of a copy that finished while no instance was visible. */
    private static String pendingError = null;

    private TextView statusView;
    private Button   pickButton;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        // Data already installed from a previous run -> straight into the game.
        if (!copying && dataInstalled()) {
            startGame();
            return;
        }

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        root.setBackgroundColor(Color.BLACK);
        int pad = (int) (24 * getResources().getDisplayMetrics().density);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("Homeworld");
        title.setTextColor(Color.WHITE);
        title.setTextSize(22);
        title.setGravity(Gravity.CENTER);

        statusView = new TextView(this);
        statusView.setText(copying ? "Copying game data…"
            : "The Homeworld game data is not installed.\n\n"
            + "Tap below and select the folder on your device that contains "
            + "Homeworld.big, HW_Music.wxd and HW_comp.vce (and Update.big, if "
            + "you have it). The files will be copied into the game.");
        statusView.setTextColor(Color.LTGRAY);
        statusView.setGravity(Gravity.CENTER);
        statusView.setPadding(0, pad, 0, pad);

        pickButton = new Button(this);
        pickButton.setText("Select data folder");
        pickButton.setEnabled(!copying);
        pickButton.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { pickDataFolder(); }
        });

        root.addView(title, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(statusView, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(pickButton, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(root);
    }

    @Override
    protected void onResume() {
        super.onResume();
        visible = this;
        // A copy started by a previous instance of this activity (e.g. before a
        // configuration change) may have finished while we were not visible.
        if (!copying && !isFinishing()) {
            if (dataInstalled()) {
                pendingError = null;
                startGame();
            } else if (pendingError != null) {
                String err = pendingError;
                pendingError = null;
                onCopyFinished(err);
            }
        }
    }

    @Override
    protected void onPause() {
        if (visible == this) visible = null;
        super.onPause();
    }

    /** TRUE once every mandatory data file is present in the engine's data dir.
     *  Files are only ever renamed into place after a complete copy, so a
     *  present file is never a truncated one. */
    private boolean dataInstalled() {
        File dir = getExternalFilesDir(null);
        if (dir == null) return false;
        for (String name : REQUIRED_FILES) {
            File f = new File(dir, name);
            if (!f.isFile() || f.length() <= 0) return false;
        }
        return true;
    }

    private static String missingList(File dir) {
        StringBuilder sb = new StringBuilder();
        for (String name : REQUIRED_FILES) {
            File f = new File(dir, name);
            if (!f.isFile() || f.length() <= 0) {
                if (sb.length() > 0) sb.append(", ");
                sb.append(name);
            }
        }
        return sb.toString();
    }

    private void pickDataFolder() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivityForResult(intent, REQ_PICK_DATA_DIR);
        } catch (Exception e) {
            Toast.makeText(this, "No folder picker available on this device",
                Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_PICK_DATA_DIR || resultCode != RESULT_OK || data == null) {
            return;
        }
        final Uri tree = data.getData();
        if (tree == null) return;
        try {
            getContentResolver().takePersistableUriPermission(
                tree, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (Exception ignored) { /* not fatal; we only read during this session */ }

        if (copying) return;
        copying = true;
        pickButton.setEnabled(false);
        statusView.setText("Copying game data…");
        final android.content.Context app = getApplicationContext();
        new Thread(new Runnable() {
            @Override public void run() { copyAndLaunch(app, tree); }
        }, "gok-data-copy").start();
    }

    /** Copy every recognised data file from the picked folder into the engine's
     *  data dir, then start the game (or report what's missing). Runs off the UI
     *  thread because the retail archives can be hundreds of MB. */
    private void copyAndLaunch(android.content.Context ctx, Uri tree) {
        final File outDir = ctx.getExternalFilesDir(null);
        String error = null;
        try {
            if (outDir == null) throw new Exception("No external files dir");
            outDir.mkdirs();

            DocumentFile root = DocumentFile.fromTreeUri(ctx, tree);
            if (root == null || !root.isDirectory()) throw new Exception("Cannot read the selected folder");

            // Index the folder's files once, lower-cased, for case-insensitive match.
            Map<String, DocumentFile> byName = new HashMap<>();
            for (DocumentFile child : root.listFiles()) {
                String name = child.getName();
                if (child.isFile() && name != null) byName.put(name.toLowerCase(java.util.Locale.ROOT), child);
            }

            int copied = 0;
            for (String canonical : DATA_FILES) {
                DocumentFile src = byName.get(canonical.toLowerCase(java.util.Locale.ROOT));
                if (src == null) continue;
                File dest = new File(outDir, canonical);
                File tmp  = new File(outDir, canonical + PARTIAL_SUFFIX);
                Log.i("GoK", "Copying " + canonical + " (" + src.length() + " bytes)");
                // Copy to a temporary name and rename only when complete: if the
                // process is killed mid-copy (it can take a while), a truncated
                // archive must never sit under the real name, where it would be
                // taken as "installed" and crash the engine on every launch.
                try (InputStream in = ctx.getContentResolver().openInputStream(src.getUri());
                     FileOutputStream out = new FileOutputStream(tmp)) {
                    if (in == null) throw new Exception("Cannot open " + canonical);
                    byte[] buf = new byte[1 << 16];
                    int n;
                    while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
                    out.getFD().sync();
                } catch (Exception e) {
                    tmp.delete();   /* don't leave a partial file behind */
                    throw new Exception("Failed copying " + canonical + ": " + e.getMessage());
                }
                if (dest.exists() && !dest.delete()) {
                    tmp.delete();
                    throw new Exception("Cannot replace " + canonical);
                }
                if (!tmp.renameTo(dest)) {
                    tmp.delete();
                    throw new Exception("Cannot install " + canonical);
                }
                copied++;
            }

            String missing = missingList(outDir);
            if (missing.length() > 0) {
                error = "The selected folder does not contain: " + missing
                      + ".\nPick the folder that holds the Homeworld data files.";
            } else {
                Log.i("GoK", "Installed " + copied + " data file(s)");
            }
        } catch (Exception e) {
            Log.e("GoK", "Data install failed", e);
            error = e.getMessage();
        }

        final String err = error;
        new Handler(Looper.getMainLooper()).post(new Runnable() {
            @Override public void run() {
                copying = false;
                // The instance that started the copy may have been destroyed
                // (and re-created) meanwhile: report to the visible one, or keep
                // the result for the next onResume.
                LauncherActivity a = visible;
                if (a != null && !a.isFinishing()) {
                    a.onCopyFinished(err);
                } else if (err != null) {
                    pendingError = err;
                }
            }
        });
    }

    private void onCopyFinished(String err) {
        if (err == null) {
            startGame();
        } else {
            if (pickButton != null) pickButton.setEnabled(true);
            if (statusView != null) statusView.setText(err);
            Toast.makeText(this, err, Toast.LENGTH_LONG).show();
        }
    }

    private void startGame() {
        startActivity(new Intent(this, HomeworldActivity.class));
        finish();
    }
}
