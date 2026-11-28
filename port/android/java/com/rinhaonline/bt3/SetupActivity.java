package com.rinhaonline.bt3;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.Settings;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Locale;

/* The app's first screen: the game data is made here, on the phone, from the player's own disc image.

   The APK holds none of the game's data. With the player's leave to read the phone's files ("all files access", asked
   for in Android's settings) the .iso files on the phone are listed and one touch on the player's disc (the USA
   release, SLUS-21678) does the rest; without it the file is picked with Android's file picker. This reads the image
   where it is, checks that it is that release unmodified, and unpacks it into
   the app's files folder as "gamedata", the layout the game reads (port/setup/native.cpp does the same for the PC
   releases; port/tools/extract_disc.py is the original):
       gamedata/disc/<the disc's loose files>      gamedata/<archive>/00000.bin ...  (each DATA/*.AFS split)
   The game starts when the unpacking ends, and at once when the data is there already (made here before, or copied
   from a computer).
   "gamedata/.installing" marks an unpacking that did not end: the next one goes on from the files already written. */
public class SetupActivity extends Activity {
    private static final String TAG = "bt3";
    private static final int PICK = 1;
    private static final String ROM_SHA1 = "caee6c2269bba89fc51eea9e7beac3adbec9dc52";   /* config/SLUS_216.78.yaml */
    private static final String DBZP_SHA1 = "4f910969e05d9b25c83af7642b60da9949a4348b";  /* config/DBZP.yaml */
    private static final int ROM_BASE = 0x100000, ROM_END = 0x2FF180;

    private static final boolean PT = Locale.getDefault().getLanguage().equals("pt");
    private static String t(String pt, String en) { return PT ? pt : en; }

    private TextView mStatus;
    private ProgressBar mBar;
    private Button mPick, mAllow;
    private LinearLayout mList;
    private File mDir;
    private boolean mScanned;
    private volatile boolean mWorking;

    private static class Stop extends Exception {
        Stop(String why) { super(why); }
    }

    private static class IsoFile {
        String path;
        long offset, size;
    }

    static boolean installed(File dir) {
        File data = new File(dir, "gamedata");
        return new File(data, "pzs3us1").isDirectory() && new File(data, "disc").isDirectory() && !new File(data, ".installing").exists();
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        File dir = mDir = getExternalFilesDir(null);
        if (dir != null && installed(dir)) {
            play();
            return;
        }
        int pad = dp(24);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, pad, pad, pad);
        box.setBackgroundColor(Color.rgb(16, 24, 40));

        TextView title = text("Rinha Online", 26, Color.WHITE);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        box.addView(title);
        box.addView(text(t("Falta o jogo: este app não traz os dados dele. Eles são feitos aqui, no telefone, a partir da imagem "
                           + "do SEU disco de Dragon Ball Z: Budokai Tenkaichi 3, versão americana (SLUS-21678), num arquivo .iso "
                           + "sem modificação.\n\n"
                           + "1. Copie o arquivo .iso do seu disco para o telefone (por exemplo, para Downloads).\n"
                           + "2. Toque nele na lista abaixo.\n"
                           + "3. Espere: são 68 mil arquivos e uns 3 GB livres. Deixe o app aberto; o jogo abre ao terminar.\n\n"
                           + "Depois de pronto o .iso pode ser apagado do telefone.",
                           "The game is missing: this app holds none of its data. It is made here, on the phone, from the image "
                           + "of YOUR disc of Dragon Ball Z: Budokai Tenkaichi 3, USA release (SLUS-21678), an unmodified .iso "
                           + "file.\n\n"
                           + "1. Copy your disc's .iso file to the phone (to Downloads, for example).\n"
                           + "2. Tap it in the list below.\n"
                           + "3. Wait: 68 thousand files and about 3 GB of free space. Keep the app open; the game starts when it ends.\n\n"
                           + "Once done, the .iso can be deleted from the phone."), 15, Color.rgb(208, 216, 232)));

        mAllow = new Button(this);
        mAllow.setText(t("Permitir que o app procure os .iso no telefone", "Let the app look for .iso files on the phone"));
        mAllow.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + getPackageName())));
                } catch (Exception e) {
                    startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                }
            }
        });
        box.addView(mAllow, margin(16));
        mList = new LinearLayout(this);
        mList.setOrientation(LinearLayout.VERTICAL);
        box.addView(mList, margin(8));
        mPick = new Button(this);
        mPick.setText(t("Escolher o arquivo em outro lugar", "Choose the file somewhere else"));
        mPick.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                pick.addCategory(Intent.CATEGORY_OPENABLE);
                pick.setType("*/*");
                startActivityForResult(pick, PICK);
            }
        });
        box.addView(mPick, margin(8));

        mBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        mBar.setMax(1000);
        mBar.setVisibility(View.GONE);
        box.addView(mBar, margin(16));
        mStatus = text("", 15, Color.WHITE);
        box.addView(mStatus, margin(8));

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.rgb(16, 24, 40));
        scroll.setFillViewport(true);
        scroll.setFitsSystemWindows(true);
        scroll.addView(box);
        setContentView(scroll);
        if (dir == null) {
            mPick.setEnabled(false);
            mAllow.setEnabled(false);
            mStatus.setText(t("A pasta de arquivos do app não pode ser usada.", "The app's files folder cannot be used."));
        } else if (new File(dir, "gamedata/.installing").exists()) {
            mStatus.setText(t("A instalação anterior não terminou. Toque no mesmo arquivo para continuar de onde parou.",
                              "The last install did not end. Tap the same file to go on from where it stopped."));
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (mList == null || mDir == null || mWorking) {
            return;
        }
        boolean allowed = Environment.isExternalStorageManager();
        mAllow.setVisibility(allowed ? View.GONE : View.VISIBLE);
        if (allowed && !mScanned) {
            mScanned = true;
            scan();
        }
    }

    /* The .iso files on the phone's shared storage (and its memory cards), biggest folders of other apps left out. */
    private static void look(File dir, int depth, ArrayList<File> found) {
        File[] list = dir.listFiles();
        if (list == null) {
            return;
        }
        for (File f : list) {
            String name = f.getName();
            if (f.isDirectory()) {
                if (depth < 6 && !name.startsWith(".") && !(depth == 0 && name.equals("Android"))) {
                    look(f, depth + 1, found);
                }
            } else if (name.toLowerCase(Locale.ROOT).endsWith(".iso") && f.length() > (64L << 20) && found.size() < 50) {
                found.add(f);
            }
        }
    }

    private void scan() {
        final TextView wait = text(t("Procurando arquivos .iso no telefone...", "Looking for .iso files on the phone..."), 15, Color.WHITE);
        mList.removeAllViews();
        mList.addView(wait);
        new Thread(new Runnable() {
            @Override
            public void run() {
                final ArrayList<File> found = new ArrayList<>();
                ArrayList<String> roots = new ArrayList<>();
                for (File d : getExternalFilesDirs(null)) { /* <volume>/Android/data/<package>/files, one per volume */
                    int cut = d == null ? -1 : d.getAbsolutePath().indexOf("/Android/");
                    if (cut > 0 && !roots.contains(d.getAbsolutePath().substring(0, cut))) {
                        roots.add(d.getAbsolutePath().substring(0, cut));
                    }
                }
                for (String root : roots) {
                    look(new File(root), 0, found);
                }
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (mWorking) {
                            return;
                        }
                        mList.removeAllViews();
                        if (found.isEmpty()) {
                            mList.addView(text(t("Nenhum arquivo .iso encontrado no telefone. Copie o do seu disco para Downloads e abra o app de novo.",
                                                 "No .iso file found on the phone. Copy your disc's to Downloads and open the app again."), 15, Color.rgb(255, 208, 128)));
                            return;
                        }
                        mList.addView(text(t("Imagens de disco no telefone (toque para instalar e jogar):",
                                             "Disc images on the phone (tap to install and play):"), 15, Color.WHITE));
                        for (final File f : found) {
                            Button b = new Button(SetupActivity.this);
                            b.setAllCaps(false);
                            b.setText(f.getName() + "\n" + String.format(Locale.ROOT, "%.2f GB", f.length() / 1e9) + " · " + f.getParentFile().getName());
                            b.setOnClickListener(new View.OnClickListener() {
                                @Override
                                public void onClick(View v) {
                                    start(null, f);
                                }
                            });
                            mList.addView(b, margin(4));
                        }
                    }
                });
            }
        }, "bt3-scan").start();
    }

    private void play() {
        Intent game = new Intent(this, RinhaActivity.class);
        String env = getIntent() != null ? getIntent().getStringExtra("env") : null;
        if (env != null) { /* testing: adb shell am start -n <package>/.SetupActivity --es env "BT3_TBO=1;BT3_NOMOVIE=1" */
            game.putExtra("env", env);
        }
        startActivity(game);
        finish();
    }

    private int dp(int n) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, n, getResources().getDisplayMetrics());
    }

    private TextView text(String s, int sp, int color) {
        TextView v = new TextView(this);
        v.setText(s);
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        v.setTextColor(color);
        v.setPadding(0, 0, 0, dp(12));
        return v;
    }

    private LinearLayout.LayoutParams margin(int top) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        p.topMargin = dp(top);
        p.gravity = Gravity.CENTER_HORIZONTAL;
        return p;
    }

    @Override
    public void onBackPressed() {
        if (mWorking) { /* leaving would stop the unpacking */
            moveTaskToBack(true);
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == PICK && result == RESULT_OK && data != null && data.getData() != null) {
            start(data.getData(), null);
        }
    }

    /* Makes the game data from the image (a picked document, or a file found on the phone), then starts the game. */
    private void start(final Uri uri, final File file) {
        final File dir = mDir;
        if (mWorking || dir == null) {
            return;
        }
        mWorking = true;
        mPick.setVisibility(View.GONE);
        mAllow.setVisibility(View.GONE);
        mList.setVisibility(View.GONE);
        mBar.setProgress(0);
        mBar.setVisibility(View.VISIBLE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        say(t("Conferindo a imagem do disco...", "Checking the disc image..."), -1);
        new Thread(new Runnable() {
            @Override
            public void run() {
                String failed = null;
                int files = 0;
                try {
                    files = install(uri, file, dir);
                } catch (Stop s) {
                    failed = s.getMessage();
                } catch (Throwable e) {
                    Log.e(TAG, "the game data could not be made", e);
                    failed = t("Não deu certo: ", "It did not work: ") + e;
                }
                final String why = failed;
                final int count = files;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        mWorking = false;
                        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                        if (why != null) {
                            mStatus.setText(why);
                            mPick.setVisibility(View.VISIBLE);
                            mList.setVisibility(View.VISIBLE);
                            mAllow.setVisibility(Environment.isExternalStorageManager() ? View.GONE : View.VISIBLE);
                            mBar.setVisibility(View.GONE);
                            return;
                        }
                        mBar.setProgress(1000);
                        mStatus.setText(t("Pronto: " + count + " arquivos. Abrindo o jogo...", "Done: " + count + " files. Starting the game..."));
                        play();
                    }
                });
            }
        }, "bt3-setup").start();
    }

    private void say(final String text, final int permille) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                mStatus.setText(text);
                if (permille >= 0) {
                    mBar.setProgress(permille);
                }
            }
        });
    }

    // ------------------------------------------------------------------------------------------- the disc image
    private static void read(FileChannel ch, long offset, ByteBuffer buf) throws IOException, Stop {
        while (buf.hasRemaining()) {
            int n = ch.read(buf, offset);
            if (n <= 0) {
                throw new Stop(t("A imagem do disco não pôde ser lida até o fim. Ela pode estar incompleta.",
                                 "The disc image could not be read to its end. It may be incomplete."));
            }
            offset += n;
        }
    }

    private static byte[] read(FileChannel ch, long offset, int size) throws IOException, Stop {
        byte[] out = new byte[size];
        read(ch, offset, ByteBuffer.wrap(out));
        return out;
    }

    private static int le32(byte[] d, int at) {
        return (d[at] & 255) | (d[at + 1] & 255) << 8 | (d[at + 2] & 255) << 16 | (d[at + 3] & 255) << 24;
    }

    /* ISO 9660: directory records from the root (as Iso::walk of port/setup/native.cpp) */
    private static void walk(FileChannel ch, long lba, int size, String dir, int depth, ArrayList<IsoFile> files) throws IOException, Stop {
        if (size < 0 || size > (8 << 20)) {
            throw new Stop(t("Este arquivo não é uma imagem de disco válida.", "This file is not a valid disc image."));
        }
        byte[] d = read(ch, lba * 2048, size);
        for (int pos = 0; pos + 34 <= size;) {
            int len = d[pos] & 255;
            if (len == 0) { /* records do not cross sectors: the rest of this one is empty */
                pos = (pos / 2048 + 1) * 2048;
                continue;
            }
            if (pos + len > size) {
                break;
            }
            long ext = le32(d, pos + 2) & 0xFFFFFFFFL, bytes = le32(d, pos + 10) & 0xFFFFFFFFL;
            int flags = d[pos + 25] & 255, nameLen = d[pos + 32] & 255;
            if (33 + nameLen > len) {
                break;
            }
            String name = new String(d, pos + 33, nameLen, java.nio.charset.StandardCharsets.ISO_8859_1);
            pos += len;
            if (nameLen == 1 && (name.charAt(0) == 0 || name.charAt(0) == 1)) {
                continue; /* this directory and its parent */
            }
            int semi = name.indexOf(';');
            if (semi >= 0) {
                name = name.substring(0, semi);
            }
            if (name.endsWith(".")) {
                name = name.substring(0, name.length() - 1);
            }
            if (name.isEmpty() || name.indexOf('/') >= 0 || name.indexOf('\\') >= 0 || name.equals("..")) {
                continue; /* (never a path out of the folder) */
            }
            if ((flags & 2) != 0) {
                if (depth < 8) {
                    walk(ch, ext, (int) Math.min(bytes, Integer.MAX_VALUE), dir + name + "/", depth + 1, files);
                }
            } else if (!files.isEmpty() && files.get(files.size() - 1).path.equals(dir + name)) {
                files.get(files.size() - 1).size += bytes; /* a file in several extents: they follow each other */
            } else {
                IsoFile f = new IsoFile();
                f.path = dir + name;
                f.offset = ext * 2048;
                f.size = bytes;
                files.add(f);
            }
        }
    }

    private static IsoFile find(ArrayList<IsoFile> files, String path) {
        for (IsoFile f : files) {
            if (f.path.equalsIgnoreCase(path)) {
                return f;
            }
        }
        return null;
    }

    private static String sha1(byte[] data) throws Exception {
        StringBuilder s = new StringBuilder();
        for (byte b : MessageDigest.getInstance("SHA-1").digest(data)) {
            s.append(String.format(Locale.ROOT, "%02x", b & 255));
        }
        return s.toString();
    }

    /* The checks of the PC setup: SHA-1 of BIN/DBZP.BIN, and of SLUS_216.78 laid out as a flat image from 0x100000. */
    private static void check(FileChannel ch, ArrayList<IsoFile> files) throws Exception {
        IsoFile slus = find(files, "SLUS_216.78"), dbzp = find(files, "BIN/DBZP.BIN");
        if (slus == null || dbzp == null || slus.size > (64 << 20) || dbzp.size > (64 << 20)) {
            throw new Stop(t("Esta não é a imagem do disco americano de Budokai Tenkaichi 3 (não há SLUS_216.78 nela).\n"
                             + "Outras regiões e a versão de Wii têm programas diferentes e não funcionam.",
                             "This is not a disc image of the USA release of Budokai Tenkaichi 3 (no SLUS_216.78 on it).\n"
                             + "Other regions and the Wii version have different programs and are not supported."));
        }
        byte[] elf = read(ch, slus.offset, (int) slus.size), menu = read(ch, dbzp.offset, (int) dbzp.size), rom = new byte[ROM_END - ROM_BASE];
        if (elf.length > 0x34 && elf[0] == 0x7F && elf[1] == 'E' && elf[2] == 'L' && elf[3] == 'F') {
            long shoff = le32(elf, 0x20) & 0xFFFFFFFFL;
            int shentsize = (elf[0x2E] & 255) | (elf[0x2F] & 255) << 8, shnum = (elf[0x30] & 255) | (elf[0x31] & 255) << 8;
            for (int i = 0; i < shnum && shentsize >= 24 && shoff + (long) (i + 1) * shentsize <= elf.length; i++) {
                int at = (int) shoff + i * shentsize; /* name, type, flags, address, offset, size */
                long type = le32(elf, at + 4) & 0xFFFFFFFFL, fl = le32(elf, at + 8), addr = le32(elf, at + 12) & 0xFFFFFFFFL;
                long off = le32(elf, at + 16) & 0xFFFFFFFFL, sz = le32(elf, at + 20) & 0xFFFFFFFFL;
                if ((fl & 2) != 0 && type != 8 && sz != 0 && addr >= ROM_BASE && addr + sz <= ROM_END && off + sz <= elf.length) {
                    System.arraycopy(elf, (int) off, rom, (int) (addr - ROM_BASE), (int) sz);
                }
            }
        }
        if (!sha1(rom).equals(ROM_SHA1) || !sha1(menu).equals(DBZP_SHA1)) {
            throw new Stop(t("Os programas do jogo neste disco não têm as somas esperadas.\n"
                             + "É preciso a versão americana sem modificação (SLUS-21678); uma imagem alterada ou danificada não funciona.",
                             "The game's programs on this disc do not have the expected checksums.\n"
                             + "The port needs the unmodified USA release (SLUS-21678); a patched or damaged image will not work."));
        }
    }

    private long mTotal, mDone;
    private int mFiles, mShown = -1;

    private void progress(long n) {
        mDone += n;
        int permille = mTotal > 0 ? (int) (mDone * 1000 / mTotal) : 0;
        if (permille != mShown) {
            mShown = permille;
            say(t("Extraindo os dados do jogo: " + permille / 10 + "%, " + mFiles + " arquivos",
                  "Unpacking the game data: " + permille / 10 + "%, " + mFiles + " files"), permille);
        }
    }

    /* Copies `size` bytes of the image at `offset` into a file; a file of that size already there is kept. */
    private void copyOut(FileChannel ch, long offset, long size, File out, ByteBuffer buf) throws IOException, Stop {
        mFiles++;
        if (out.isFile() && out.length() == size) {
            return;
        }
        try (FileOutputStream o = new FileOutputStream(out)) {
            FileChannel w = o.getChannel();
            while (size > 0) {
                buf.clear();
                buf.limit((int) Math.min(size, buf.capacity()));
                read(ch, offset, buf);
                buf.flip();
                offset += buf.remaining();
                size -= buf.remaining();
                while (buf.hasRemaining()) {
                    w.write(buf);
                }
            }
        } catch (Stop s) {
            out.delete();
            throw s;
        } catch (IOException e) {
            out.delete();
            throw new Stop(t("Não foi possível gravar " + out.getName() + ". O armazenamento do telefone está cheio?",
                             "Could not write " + out.getName() + ". Is the phone's storage full?"));
        }
    }

    private int install(Uri uri, File file, File dir) throws Exception {
        File data = new File(dir, "gamedata"), marker = new File(data, ".installing");
        ParcelFileDescriptor pfd = null;
        FileInputStream opened = null;
        try {
            if (file != null) {
                opened = new FileInputStream(file);
            } else {
                pfd = getContentResolver().openFileDescriptor(uri, "r");
                opened = pfd == null ? null : new FileInputStream(pfd.getFileDescriptor());
            }
        } catch (Exception e) {
            opened = null;
        }
        if (opened == null) {
            throw new Stop(t("O arquivo não pôde ser aberto.", "The file could not be opened."));
        }
        try (ParcelFileDescriptor keep = pfd; FileInputStream in = opened) {
            FileChannel ch = in.getChannel();
            byte[] pvd;
            try {
                pvd = read(ch, 16 * 2048, 2048);
            } catch (IOException e) { /* a pipe: the file is not on the phone (a cloud folder) */
                throw new Stop(t("Este arquivo não está guardado no telefone. Baixe ou copie o .iso para o telefone (Downloads) e escolha de novo.",
                                 "This file is not stored on the phone. Download or copy the .iso to the phone (Downloads) and choose it again."));
            }
            if (pvd[0] != 1 || pvd[1] != 'C' || pvd[2] != 'D' || pvd[3] != '0' || pvd[4] != '0' || pvd[5] != '1') {
                throw new Stop(t("Este arquivo não é uma imagem de disco (.iso). Imagens comprimidas (.chd, .cso, .gz, .zip, .7z) "
                                 + "precisam ser convertidas para .iso antes.",
                                 "This file is not a disc image (.iso). Compressed images (.chd, .cso, .gz, .zip, .7z) have to be "
                                 + "converted to .iso first."));
            }
            ArrayList<IsoFile> files = new ArrayList<>(), take = new ArrayList<>();
            walk(ch, le32(pvd, 156 + 2) & 0xFFFFFFFFL, le32(pvd, 156 + 10), "", 0, files);
            check(ch, files);
            mTotal = mDone = 0;
            mFiles = 0;
            mShown = -1;
            for (IsoFile f : files) {
                String u = f.path.toUpperCase(Locale.ROOT);
                if (u.equals("SLUS_216.78") || u.startsWith("BIN/") || u.startsWith("DATA/")) {
                    take.add(f);
                    mTotal += f.size;
                }
            }
            if (!marker.exists() && dir.getUsableSpace() < mTotal + (200L << 20)) {
                throw new Stop(t("Falta espaço no telefone: são precisos " + (mTotal + (200L << 20)) / 1000000000.0f + " GB livres.",
                                 "Not enough free space on the phone: " + (mTotal + (200L << 20)) / 1000000000.0f + " GB are needed."));
            }
            data.mkdirs();
            if (!marker.exists() && !marker.createNewFile()) {
                throw new Stop(t("Não foi possível gravar na pasta do app.", "Could not write to the app's folder."));
            }
            ByteBuffer buf = ByteBuffer.allocateDirect(1 << 20);
            for (IsoFile f : take) {
                String u = f.path.toUpperCase(Locale.ROOT);
                if (!(u.startsWith("DATA/") && u.endsWith(".AFS"))) {
                    File out = new File(data, "disc/" + u); /* upper case, as the game asks for them */
                    out.getParentFile().mkdirs();
                    copyOut(ch, f.offset, f.size, out, buf);
                    progress(f.size);
                    continue;
                }
                /* an AFS archive: "AFS\0", the number of entries, then (offset, size) of each; one loose file per entry */
                File sub = new File(data, u.substring(5, u.length() - 4).toLowerCase(Locale.ROOT));
                byte[] head = read(ch, f.offset, 8);
                long count = le32(head, 4) & 0xFFFFFFFFL;
                String damaged = t("Um arquivo do disco (" + f.path + ") está danificado.", "An archive on the disc (" + f.path + ") is damaged.");
                if (head[0] != 'A' || head[1] != 'F' || head[2] != 'S' || head[3] != 0 || count * 8 + 8 > f.size || count > 1000000) {
                    throw new Stop(damaged);
                }
                sub.mkdirs();
                ByteBuffer table = ByteBuffer.allocate((int) count * 8).order(ByteOrder.LITTLE_ENDIAN);
                read(ch, f.offset + 8, table);
                long inArchive = 0;
                for (int i = 0; i < count; i++) {
                    long at = table.getInt(i * 8) & 0xFFFFFFFFL, size = table.getInt(i * 8 + 4) & 0xFFFFFFFFL;
                    if (at + size > f.size) {
                        throw new Stop(damaged);
                    }
                    copyOut(ch, f.offset + at, size, new File(sub, String.format(Locale.ROOT, "%05d.bin", i)), buf);
                    inArchive += size;
                    progress(size);
                }
                progress(f.size > inArchive ? f.size - inArchive : 0); /* the archive's table and padding */
            }
            if (!marker.delete()) {
                throw new Stop(t("Não foi possível terminar a instalação.", "Could not finish the install."));
            }
            return mFiles;
        }
    }
}
