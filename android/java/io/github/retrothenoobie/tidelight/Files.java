package io.github.retrothenoobie.tidelight;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.database.Cursor;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.webkit.MimeTypeMap;
import java.io.File;
import java.io.IOException;
import java.util.Locale;

/** Files in the Downloads folder of the phone. A place is a content address, or a path before Android 10. */
final class Files {
    private Files() {}

    static String typeOf(String name) {
        String type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT));
        return type == null ? "application/octet-stream" : type;
    }

    /** Gives a name without an ending the one that fits its type. */
    static String withEnding(String name, String type) {
        if (name.lastIndexOf('.') > 0 || type == null) return name;
        String ending = MimeTypeMap.getSingleton().getExtensionFromMimeType(type.split(";")[0].trim());
        return ending == null ? name : name + "." + ending;
    }

    /** Makes an unfinished file that other apps don't see as a finished one. */
    static String make(String name) throws IOException {
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues values = new ContentValues();
            values.put(MediaStore.Downloads.DISPLAY_NAME, name);
            values.put(MediaStore.Downloads.MIME_TYPE, typeOf(name));
            values.put(MediaStore.Downloads.IS_PENDING, 1);
            Uri made = resolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (made == null) throw new IOException("No place for files");
            return made.toString();
        }
        File folder = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
        folder.mkdirs();
        int dot = name.lastIndexOf('.') > 0 ? name.lastIndexOf('.') : name.length();
        for (int i = 0; i < 1000; i++) {
            File file = new File(folder, name.substring(0, dot) + (i == 0 ? "" : " (" + i + ")") + name.substring(dot));
            File part = new File(file.getPath() + ".part");
            if (!file.exists() && part.createNewFile()) return file.getPath();
        }
        throw new IOException("No free name");
    }

    /** For writing at any place in the file. */
    static ParcelFileDescriptor write(String place) throws IOException {
        if (place.startsWith("content:")) {
            ParcelFileDescriptor file = resolver().openFileDescriptor(Uri.parse(place), "rw");
            if (file == null) throw new IOException("The file is gone");
            return file;
        }
        return ParcelFileDescriptor.open(new File(place + ".part"), ParcelFileDescriptor.MODE_READ_WRITE);
    }

    /** The file is complete. Returns its place, which may be a new one. */
    static String finish(String place) throws IOException {
        if (place.startsWith("content:")) {
            ContentValues values = new ContentValues();
            values.put("is_pending", 0);
            resolver().update(Uri.parse(place), values, null, null);
            return place;
        }
        File file = new File(place);
        if (!new File(place + ".part").renameTo(file)) throw new IOException("The file could not get its name");
        MediaScannerConnection.scanFile(App.context, new String[] {place}, null, (path, uri) -> {
            if (uri == null) return;
            for (Core.Load load : Core.loads()) if (load.place.equals(path)) Core.editLoad(load.id, load.name, load.type, uri.toString(), load.open);
        });
        return place;
    }

    /** The name that the file got in the end, as another one may have had it already. */
    static String name(String place, String otherwise) {
        if (!place.startsWith("content:")) return new File(place).getName();
        try (Cursor found = resolver().query(Uri.parse(place), new String[] {MediaStore.MediaColumns.DISPLAY_NAME}, null, null, null)) {
            return found != null && found.moveToFirst() && found.getString(0) != null ? found.getString(0) : otherwise;
        } catch (RuntimeException e) {
            return otherwise;
        }
    }

    static boolean isThere(String place) {
        if (place.isEmpty()) return false;
        if (!place.startsWith("content:")) return new File(place).exists() || new File(place + ".part").exists();
        try (ParcelFileDescriptor file = resolver().openFileDescriptor(Uri.parse(place), "r")) {
            return file != null;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    static void delete(String place) {
        if (place.isEmpty()) return;
        try {
            if (place.startsWith("content:")) {
                resolver().delete(Uri.parse(place), null, null);
            } else {
                new File(place).delete();
                new File(place + ".part").delete();
            }
        } catch (RuntimeException e) {
            // It is gone already, or belongs to another app by now.
        }
    }

    private static ContentResolver resolver() {
        return App.context.getContentResolver();
    }
}
