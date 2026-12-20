package com.any2mp3;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ContentResolver;
import android.content.Intent;
import android.database.Cursor;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.AdapterView;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import com.any2mp3.converter.ConversionEngine;
import com.any2mp3.metadata.AudioMetadata;
import com.any2mp3.metadata.Id3v23Writer;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {

    private static final int REQ_PICK = 1001;
    private static final int REQ_FOLDER = 1002;
    private static final int MAX_FILES = 40;
    private static final int[] BITRATES = {128, 192, 256, 320};

    private final ArrayList<SelectedItem> selected = new ArrayList<>();
    private final Handler main = new Handler(Looper.getMainLooper());

    private ExecutorService executor;
    private Uri outputTree;
    private boolean running;
    private volatile boolean cancelRequested;
    private boolean pendingStart;
    private int bitrateKbps = 192;
    private boolean exportLrc = true;

    private TextView tvCount;
    private TextView tvFolder;
    private TextView tvStatus;
    private TextView tvLog;
    private TextView tvClear;
    private LinearLayout fileList;
    private Spinner spBitrate;
    private CheckBox cbLrc;
    private ProgressBar progress;
    private Button btnPick;
    private Button btnFolder;
    private Button btnConvert;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        executor = Executors.newSingleThreadExecutor();

        tvCount = findViewById(R.id.tvCount);
        tvFolder = findViewById(R.id.tvFolder);
        tvStatus = findViewById(R.id.tvStatus);
        tvLog = findViewById(R.id.tvLog);
        tvClear = findViewById(R.id.tvClear);
        fileList = findViewById(R.id.fileList);
        spBitrate = findViewById(R.id.spBitrate);
        cbLrc = findViewById(R.id.cbLrc);
        progress = findViewById(R.id.progress);
        btnPick = findViewById(R.id.btnPick);
        btnFolder = findViewById(R.id.btnFolder);
        btnConvert = findViewById(R.id.btnConvert);

        tvCount.setText(getString(R.string.file_count, 0));
        spBitrate.setSelection(1);
        cbLrc.setChecked(true);

        btnPick.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openFilePicker();
            }
        });
        btnFolder.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openFolderPicker();
            }
        });
        btnConvert.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (running) {
                    cancelRequested = true;
                    btnConvert.setEnabled(false);
                    tvStatus.setText("正在取消…");
                } else {
                    startConversion();
                }
            }
        });
        tvClear.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!running) {
                    selected.clear();
                    renderFiles();
                }
            }
        });
        spBitrate.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (position >= 0 && position < BITRATES.length) {
                    bitrateKbps = BITRATES[position];
                }
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });
        cbLrc.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton buttonView, boolean isChecked) {
                exportLrc = isChecked;
            }
        });
        findViewById(R.id.tvLicense).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showAbout();
            }
        });

        if (savedInstanceState != null) {
            String tree = savedInstanceState.getString("outputTree");
            if (tree != null) {
                outputTree = Uri.parse(tree);
                tvFolder.setText(getString(R.string.folder_selected, queryTreeName(outputTree)));
            }
            exportLrc = savedInstanceState.getBoolean("exportLrc", true);
            cbLrc.setChecked(exportLrc);
        }
        renderFiles();
    }

    private void openFilePicker() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try {
            startActivityForResult(intent, REQ_PICK);
        } catch (ActivityNotFoundException e) {
            toast("没有可用的系统文件选择器");
        }
    }

    private void openFolderPicker() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
        try {
            startActivityForResult(intent, REQ_FOLDER);
        } catch (ActivityNotFoundException e) {
            toast("没有可用的文件夹选择器");
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK) {
            if (resultCode == RESULT_OK && data != null) {
                handlePicked(data);
            }
            return;
        }
        if (requestCode == REQ_FOLDER) {
            boolean wasPending = pendingStart;
            pendingStart = false;
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                handleFolder(data);
                if (wasPending) {
                    startConversion();
                }
            }
        }
    }

    private void handlePicked(Intent data) {
        List<Uri> uris = new ArrayList<>();
        ClipData clip = data.getClipData();
        if (clip != null) {
            for (int i = 0; i < clip.getItemCount(); i++) {
                Uri uri = clip.getItemAt(i).getUri();
                if (uri != null) {
                    uris.add(uri);
                }
            }
        } else if (data.getData() != null) {
            uris.add(data.getData());
        }
        for (Uri uri : uris) {
            addSelected(uri);
        }
        renderFiles();
    }

    private void addSelected(Uri uri) {
        for (SelectedItem item : selected) {
            if (item.uri.equals(uri)) {
                toast(getString(R.string.duplicate, item.name));
                return;
            }
        }
        if (selected.size() >= MAX_FILES) {
            toast("一次最多转换 " + MAX_FILES + " 个文件");
            return;
        }
        String name = queryDisplayName(uri);
        if (name == null || name.length() == 0) {
            name = "audio";
        }
        if (!isSupported(uri, name)) {
            toast(getString(R.string.unsupported, name));
            return;
        }
        long size = querySize(uri);
        try {
            getContentResolver().takePersistableUriPermission(uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (Exception ignored) {
        }
        selected.add(new SelectedItem(uri, name, size));
    }

    private boolean isSupported(Uri uri, String name) {
        if (FormatDetector.looksSupported(name)) {
            return true;
        }
        String mime = getContentResolver().getType(uri);
        if (mime == null) {
            return false;
        }
        if (mime.startsWith("audio/")) {
            return true;
        }
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".3gp") || lower.endsWith(".3gpp")
                || lower.endsWith(".mka") || lower.endsWith(".mkv");
    }

    private void handleFolder(Intent data) {
        Uri tree = data.getData();
        if (tree == null) {
            return;
        }
        int flags = data.getFlags() & (Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        try {
            getContentResolver().takePersistableUriPermission(tree, flags);
        } catch (Exception ignored) {
        }
        outputTree = tree;
        tvFolder.setText(getString(R.string.folder_selected, queryTreeName(tree)));
    }

    private String queryTreeName(Uri tree) {
        try {
            Uri doc = DocumentsContract.buildDocumentUriUsingTree(tree,
                    DocumentsContract.getTreeDocumentId(tree));
            String name = queryDisplayName(doc);
            if (name != null && name.length() > 0) {
                return name;
            }
        } catch (Exception ignored) {
        }
        return getString(R.string.folder_unknown);
    }

    private void renderFiles() {
        fileList.removeAllViews();
        tvCount.setText(getString(R.string.file_count, selected.size()));
        tvClear.setVisibility(selected.isEmpty() ? View.GONE : View.VISIBLE);

        for (final SelectedItem item : selected) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackgroundResource(R.drawable.bg_file_row);
            row.setPadding(dp(12), dp(10), dp(6), dp(10));
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rowLp.bottomMargin = dp(8);
            row.setLayoutParams(rowLp);

            TextView icon = new TextView(this);
            icon.setText("♪");
            icon.setTextSize(20);
            icon.setTextColor(getColor(R.color.primary));
            icon.setGravity(Gravity.CENTER);
            icon.setLayoutParams(new LinearLayout.LayoutParams(dp(34), dp(34)));
            row.addView(icon);

            LinearLayout texts = new LinearLayout(this);
            texts.setOrientation(LinearLayout.VERTICAL);
            texts.setLayoutParams(new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView nameView = new TextView(this);
            nameView.setText(item.name);
            nameView.setTextColor(getColor(R.color.text_primary));
            nameView.setTextSize(14);
            nameView.setMaxLines(2);
            nameView.setEllipsize(TextUtils.TruncateAt.END);
            texts.addView(nameView);

            TextView sizeView = new TextView(this);
            sizeView.setText(item.size > 0 ? formatSize(item.size) : getString(R.string.file_size_unknown));
            sizeView.setTextColor(getColor(R.color.text_tertiary));
            sizeView.setTextSize(11);
            sizeView.setPadding(0, dp(2), 0, 0);
            texts.addView(sizeView);

            row.addView(texts);

            TextView remove = new TextView(this);
            remove.setText("✕");
            remove.setTextSize(16);
            remove.setTextColor(getColor(R.color.text_tertiary));
            remove.setGravity(Gravity.CENTER);
            remove.setPadding(dp(10), dp(6), dp(10), dp(6));
            remove.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (!running) {
                        selected.remove(item);
                        renderFiles();
                    }
                }
            });
            row.addView(remove);

            fileList.addView(row);
        }
    }

    private void startConversion() {
        if (running) {
            return;
        }
        if (selected.isEmpty()) {
            toast(getString(R.string.need_files));
            return;
        }
        if (outputTree == null) {
            pendingStart = true;
            toast(getString(R.string.need_folder));
            openFolderPicker();
            return;
        }

        running = true;
        cancelRequested = false;
        setBusy(true);
        progress.setProgress(0);
        tvLog.setText("");
        tvLog.setVisibility(View.GONE);
        tvStatus.setText(R.string.status_idle);

        final List<SelectedItem> items = new ArrayList<>(selected);
        final int bitrate = bitrateKbps;
        final boolean wantLrc = exportLrc;

        executor.execute(new Runnable() {
            @Override
            public void run() {
                int ok = 0;
                int fail = 0;
                boolean cancelled = false;
                try {
                    for (int i = 0; i < items.size(); i++) {
                        if (cancelRequested) {
                            cancelled = true;
                            break;
                        }
                        final SelectedItem item = items.get(i);
                        final int index = i;
                        post(new Runnable() {
                            @Override
                            public void run() {
                                tvStatus.setText(getString(R.string.converting,
                                        index + 1, items.size(), item.name));
                            }
                        });

                        File src = null;
                        File raw = null;
                        File tagged = null;
                        try {
                            src = File.createTempFile("a2m_in_", "." + extensionOf(item.name), getCacheDir());
                            copyUriToFile(item.uri, src);

                            raw = File.createTempFile("a2m_raw_", ".mp3", getCacheDir());
                            ConversionEngine.Result result = ConversionEngine.convert(
                                    src, raw, bitrate,
                                    new ConversionEngine.Callback() {
                                        @Override
                                        public void onStage(String stage) {
                                            final String text = getString(R.string.converting,
                                                    index + 1, items.size(), item.name)
                                                    + " · " + stage;
                                            post(new Runnable() {
                                                @Override
                                                public void run() {
                                                    tvStatus.setText(text);
                                                }
                                            });
                                        }

                                        @Override
                                        public void onMetadata(AudioMetadata metadata) {
                                            final String flags = metadataFlags(metadata);
                                            if (flags.length() > 0) {
                                                final String text = getString(R.string.converting,
                                                        index + 1, items.size(), item.name) + flags;
                                                post(new Runnable() {
                                                    @Override
                                                    public void run() {
                                                        tvStatus.setText(text);
                                                    }
                                                });
                                            }
                                        }

                                        @Override
                                        public void onProgress(int percent) {
                                            final int overall = (int) ((index * 100L + percent) / items.size());
                                            post(new Runnable() {
                                                @Override
                                                public void run() {
                                                    progress.setProgress(Math.min(100, Math.max(0, overall)));
                                                }
                                            });
                                        }
                                    },
                                    new ConversionEngine.CancelSignal() {
                                        @Override
                                        public boolean isCancelled() {
                                            return cancelRequested;
                                        }
                                    });
                            if (cancelRequested) {
                                throw new ConversionEngine.CancelledException();
                            }
                            if (raw.length() == 0) {
                                throw new IOException("未解码出音频数据");
                            }

                            AudioMetadata meta = result.metadata != null
                                    ? result.metadata : new AudioMetadata();
                            if (!FormatDetector.NCM.equals(result.sourceFormat)) {
                                fillMissingMetadata(src, meta);
                            }

                            tagged = File.createTempFile("a2m_tag_", ".mp3", getCacheDir());
                            Id3v23Writer.write(raw, tagged, meta, baseName(item.name));

                            Uri outUri = createOutputDocument(baseName(item.name) + ".mp3", "audio/mpeg");
                            boolean copied = false;
                            try {
                                copyFileToUri(tagged, outUri);
                                copied = true;
                            } finally {
                                if (!copied) {
                                    deleteDocumentQuietly(outUri);
                                }
                            }
                            ok++;

                            boolean lrcWritten = false;
                            if (wantLrc && meta.hasLyrics()) {
                                lrcWritten = writeLrc(baseName(item.name), meta.lyrics);
                            }

                            final String detail = "已保存 · " + formatLabel(result)
                                    + (meta.hasCover() ? " · 封面" : "")
                                    + (meta.hasLyrics() ? " · 歌词" : "")
                                    + (lrcWritten ? " · LRC" : "")
                                    + " · " + formatSize(tagged.length());
                            post(new Runnable() {
                                @Override
                                public void run() {
                                    appendLog(getString(R.string.log_prefix_ok) + item.name + " → " + detail);
                                }
                            });
                        } catch (ConversionEngine.CancelledException ce) {
                            cancelled = true;
                            break;
                        } catch (Throwable t) {
                            fail++;
                            final String message = friendlyError(t);
                            post(new Runnable() {
                                @Override
                                public void run() {
                                    appendLog(getString(R.string.log_prefix_fail) + item.name + "：" + message);
                                }
                            });
                        } finally {
                            deleteQuietly(src);
                            deleteQuietly(raw);
                            deleteQuietly(tagged);
                        }
                    }
                } finally {
                    final int okFinal = ok;
                    final int failFinal = fail;
                    final boolean cancelledFinal = cancelled || cancelRequested;
                    post(new Runnable() {
                        @Override
                        public void run() {
                            finishConversion(okFinal, failFinal, cancelledFinal);
                        }
                    });
                }
            }
        });
    }

    private boolean writeLrc(String baseName, String lyrics) {
        Uri uri = null;
        try {
            uri = createOutputDocument(baseName + ".lrc", "text/plain");
            OutputStream out = getContentResolver().openOutputStream(uri, "w");
            if (out == null) {
                out = getContentResolver().openOutputStream(uri);
            }
            if (out == null) {
                deleteDocumentQuietly(uri);
                return false;
            }
            try (OutputStream output = out) {
                output.write(lyrics.getBytes(StandardCharsets.UTF_8));
                output.flush();
            }
            return true;
        } catch (Exception e) {
            deleteDocumentQuietly(uri);
            return false;
        }
    }

    private String formatLabel(ConversionEngine.Result result) {
        if (FormatDetector.NCM.equals(result.sourceFormat)) {
            return "NCM/" + ConversionEngine.label(result.innerFormat == null ? "unknown" : result.innerFormat);
        }
        return ConversionEngine.label(result.sourceFormat);
    }

    private static String metadataFlags(AudioMetadata metadata) {
        StringBuilder sb = new StringBuilder();
        if (metadata != null && metadata.hasCover()) {
            sb.append(" · 封面");
        }
        if (metadata != null && metadata.hasLyrics()) {
            sb.append(" · 歌词");
        }
        return sb.toString();
    }

    private void finishConversion(int ok, int fail, boolean cancelled) {
        running = false;
        cancelRequested = false;
        setBusy(false);
        if (cancelled) {
            tvStatus.setText(R.string.cancelled);
            if (ok > 0) {
                toast(getString(R.string.done_summary, ok, fail));
            }
        } else {
            progress.setProgress(100);
            tvStatus.setText(getString(R.string.done_summary, ok, fail));
            toast(getString(R.string.done_summary, ok, fail));
        }
    }

    private void setBusy(boolean busy) {
        btnPick.setEnabled(!busy);
        btnFolder.setEnabled(!busy);
        spBitrate.setEnabled(!busy);
        cbLrc.setEnabled(!busy);
        btnConvert.setEnabled(true);
        btnConvert.setText(busy ? R.string.cancel_button : R.string.convert_button);
        if (busy) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        } else {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
    }

    private Uri createOutputDocument(String fileName, String mime) throws IOException {
        if (outputTree == null) {
            throw new IOException("尚未选择保存文件夹");
        }
        ContentResolver resolver = getContentResolver();
        Uri parent = DocumentsContract.buildDocumentUriUsingTree(outputTree,
                DocumentsContract.getTreeDocumentId(outputTree));
        String desired = sanitizeFileName(fileName);
        String[] mimes = mime.equals("text/plain")
                ? new String[]{"text/plain", "application/octet-stream"}
                : new String[]{"audio/mpeg", "audio/mp3", "application/octet-stream"};
        Exception last = null;
        for (int attempt = 0; attempt < 20; attempt++) {
            String candidate = attempt == 0 ? desired : insertSuffix(desired, " (" + (attempt + 1) + ")");
            for (String candidateMime : mimes) {
                try {
                    Uri doc = DocumentsContract.createDocument(resolver, parent, candidateMime, candidate);
                    if (doc != null) {
                        return doc;
                    }
                } catch (Exception e) {
                    last = e;
                }
            }
        }
        throw new IOException("无法在所选文件夹创建文件，请换一个文件夹", last);
    }

    private void copyUriToFile(Uri uri, File dest) throws IOException {
        InputStream in = getContentResolver().openInputStream(uri);
        if (in == null) {
            throw new IOException("无法读取所选文件");
        }
        try (InputStream input = in) {
            try (OutputStream output = new FileOutputStream(dest)) {
                byte[] buffer = new byte[128 * 1024];
                int n;
                while ((n = input.read(buffer)) > 0) {
                    output.write(buffer, 0, n);
                }
            }
        }
    }

    private void copyFileToUri(File source, Uri dest) throws IOException {
        OutputStream out = null;
        try {
            out = getContentResolver().openOutputStream(dest, "w");
        } catch (Exception ignored) {
        }
        if (out == null) {
            out = getContentResolver().openOutputStream(dest);
        }
        if (out == null) {
            throw new IOException("无法写入输出文件");
        }
        try (InputStream input = new java.io.FileInputStream(source)) {
            try (OutputStream output = out) {
                byte[] buffer = new byte[128 * 1024];
                int n;
                while ((n = input.read(buffer)) > 0) {
                    output.write(buffer, 0, n);
                }
            }
        }
    }

    private void deleteDocumentQuietly(Uri uri) {
        if (uri == null) {
            return;
        }
        try {
            DocumentsContract.deleteDocument(getContentResolver(), uri);
        } catch (Exception ignored) {
        }
    }

    private String queryDisplayName(Uri uri) {
        String name = null;
        try (Cursor cursor = getContentResolver().query(uri,
                new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (index >= 0 && !cursor.isNull(index)) {
                    name = cursor.getString(index);
                }
            }
        } catch (Exception ignored) {
        }
        if (name == null) {
            name = uri.getLastPathSegment();
        }
        return name;
    }

    private long querySize(Uri uri) {
        try (Cursor cursor = getContentResolver().query(uri,
                new String[]{OpenableColumns.SIZE}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int index = cursor.getColumnIndex(OpenableColumns.SIZE);
                if (index >= 0 && !cursor.isNull(index)) {
                    return cursor.getLong(index);
                }
            }
        } catch (Exception ignored) {
        }
        return -1;
    }

    private void fillMissingMetadata(File src, AudioMetadata meta) {
        boolean needText = meta.title == null || meta.artist == null || meta.album == null;
        boolean needCover = !meta.hasCover();
        if (!needText && !needCover) {
            return;
        }
        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        try {
            retriever.setDataSource(src.getAbsolutePath());
            if (meta.title == null) {
                meta.title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE);
            }
            if (meta.artist == null) {
                meta.artist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST);
            }
            if (meta.album == null) {
                meta.album = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM);
            }
            if (meta.albumArtist == null) {
                meta.albumArtist = retriever.extractMetadata(
                        MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST);
            }
            if (meta.composer == null) {
                meta.composer = retriever.extractMetadata(
                        MediaMetadataRetriever.METADATA_KEY_COMPOSER);
            }
            if (meta.year == null) {
                meta.year = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_YEAR);
            }
            if (meta.genre == null) {
                meta.genre = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_GENRE);
            }
            if (meta.durationMs <= 0) {
                String duration = retriever.extractMetadata(
                        MediaMetadataRetriever.METADATA_KEY_DURATION);
                if (duration != null) {
                    try {
                        meta.durationMs = Long.parseLong(duration);
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
            if (needCover) {
                byte[] picture = retriever.getEmbeddedPicture();
                if (picture != null && picture.length > 0 && picture.length <= 16 * 1024 * 1024) {
                    meta.cover = picture;
                    meta.coverMime = guessImageMime(picture);
                }
            }
        } catch (Exception ignored) {
        } finally {
            try {
                retriever.release();
            } catch (Exception ignored) {
            }
        }
    }

    private static String guessImageMime(byte[] b) {
        if (b.length >= 3 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8) {
            return "image/jpeg";
        }
        if (b.length >= 8 && (b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G') {
            return "image/png";
        }
        return "image/jpeg";
    }

    private String friendlyError(Throwable t) {
        if (t instanceof ConversionEngine.CancelledException) {
            return "已取消";
        }
        if (t instanceof OutOfMemoryError) {
            return "内存不足，封面可能过大";
        }
        if (t instanceof SecurityException) {
            return "没有权限读取所选文件，请重新选择";
        }
        String message = t.getMessage();
        if (message == null || message.length() == 0) {
            message = t.getClass().getSimpleName();
        }
        return message;
    }

    private void appendLog(String line) {
        tvLog.setVisibility(View.VISIBLE);
        CharSequence old = tvLog.getText();
        String text = (old == null ? "" : old.toString()) + line + "\n";
        if (text.length() > 8000) {
            text = text.substring(text.length() - 8000);
        }
        tvLog.setText(text);
    }

    private void showAbout() {
        new AlertDialog.Builder(this)
                .setTitle(R.string.dialog_about_title)
                .setMessage(R.string.dialog_about_message)
                .setPositiveButton(R.string.dialog_ok, null)
                .show();
    }

    private void post(Runnable runnable) {
        if (!isFinishing() && !isDestroyed()) {
            main.post(runnable);
        }
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    private int dp(int value) {
        float density = getResources().getDisplayMetrics().density;
        return Math.round(value * density);
    }

    private static String formatSize(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        if (bytes < 1024L * 1024L) {
            return String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0);
        }
        if (bytes < 1024L * 1024L * 1024L) {
            return String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0));
        }
        return String.format(Locale.ROOT, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0));
    }

    private static String baseName(String fileName) {
        String name = fileName;
        int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        int dot = name.lastIndexOf('.');
        if (dot > 0) {
            name = name.substring(0, dot);
        }
        name = name.trim();
        if (name.length() == 0) {
            name = "audio";
        }
        if (name.length() > 80) {
            name = name.substring(0, 80);
        }
        return name;
    }

    private static String extensionOf(String fileName) {
        int dot = fileName.lastIndexOf('.');
        if (dot >= 0 && dot + 1 < fileName.length()) {
            String ext = fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
            StringBuilder safe = new StringBuilder();
            for (int i = 0; i < ext.length() && safe.length() < 8; i++) {
                char c = ext.charAt(i);
                if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')) {
                    safe.append(c);
                }
            }
            if (safe.length() > 0) {
                return safe.toString();
            }
        }
        return "bin";
    }

    private static String sanitizeFileName(String fileName) {
        String name = fileName.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").trim();
        if (name.length() == 0) {
            name = "audio.mp3";
        }
        if (name.length() > 120) {
            int dot = name.lastIndexOf('.');
            String ext = dot > 0 ? name.substring(dot) : ".mp3";
            name = name.substring(0, 120 - ext.length()) + ext;
        }
        return name;
    }

    private static String insertSuffix(String fileName, String suffix) {
        int dot = fileName.lastIndexOf('.');
        if (dot <= 0) {
            return fileName + suffix;
        }
        return fileName.substring(0, dot) + suffix + fileName.substring(dot);
    }

    private static void deleteQuietly(File file) {
        if (file != null) {
            try {
                //noinspection ResultOfMethodCallIgnored
                file.delete();
            } catch (Exception ignored) {
            }
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        if (outputTree != null) {
            outState.putString("outputTree", outputTree.toString());
        }
        outState.putBoolean("exportLrc", exportLrc);
    }

    @Override
    protected void onDestroy() {
        cancelRequested = true;
        if (executor != null) {
            executor.shutdownNow();
        }
        main.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    private static final class SelectedItem {
        final Uri uri;
        final String name;
        final long size;

        SelectedItem(Uri uri, String name, long size) {
            this.uri = uri;
            this.name = name;
            this.size = size;
        }
    }
}
