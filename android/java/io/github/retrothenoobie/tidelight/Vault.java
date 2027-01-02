package io.github.retrothenoobie.tidelight;

import android.app.KeyguardManager;
import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyPermanentlyInvalidatedException;
import android.security.keystore.KeyProperties;
import android.security.keystore.UserNotAuthenticatedException;
import android.util.AtomicFile;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * The encrypted file of passwords, cards, addresses and texts.
 *
 * A random key encrypts the entries (AES-256-GCM). That key is in the file too, but encrypted with a key of the Android
 * Keystore, which never leaves it and works only for a few seconds after the person unlocked the phone's screen lock for it.
 * While the vault is open, the first key and the entries are in the memory of this process.
 */
final class Vault {
    /** What opening it can come to. */
    enum Opened { YES, ASK, LOST, BROKEN }

    private static final String ALIAS = "tidelight-vault";
    private static final byte[] PURPOSE = "tidelight vault 1".getBytes(StandardCharsets.US_ASCII);
    private static final int FORMAT = 1;
    /** Closed so long after its last use, and after Tidelight was left. */
    private static final long USED = 5 * 60_000;
    private static final long LEFT = 60_000;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Runnable CHECK = Vault::isOpen;
    private static byte[] key;
    private static byte[] wrapped;
    private static long until;
    /** Told when the vault closes, to take its entries off the screen. */
    static Runnable closed = () -> {};

    private Vault() {}

    private static AtomicFile file() {
        return new AtomicFile(new File(App.context.getFilesDir(), "vault"));
    }

    static boolean exists() {
        return !App.isPrivate && (file().getBaseFile().exists() || new File(file().getBaseFile().getPath() + ".bak").exists());
    }

    static boolean hasScreenLock() {
        return ((KeyguardManager) App.context.getSystemService(Context.KEYGUARD_SERVICE)).isDeviceSecure();
    }

    static boolean isOpen() {
        if (key == null) return false;
        if (SystemClock.elapsedRealtime() < until) return true;
        close();
        return false;
    }

    /** It was used: it stays open a while longer. */
    static void used() {
        if (key != null) stay(USED);
    }

    /** Tidelight isn't on the screen any more. */
    static void left() {
        if (key != null) stay(Math.min(LEFT, until - SystemClock.elapsedRealtime()));
    }

    private static void stay(long time) {
        until = SystemClock.elapsedRealtime() + time;
        MAIN.removeCallbacks(CHECK);
        MAIN.postDelayed(CHECK, Math.max(0, time) + 50);
    }

    static void close() {
        if (key != null) Arrays.fill(key, (byte) 0);
        key = null;
        Core.vaultClose();
        MAIN.removeCallbacks(CHECK);
        closed.run();
    }

    /** Opens it, or makes a new one. ASK means that the person has to unlock the screen lock first. */
    static Opened open() {
        if (App.isPrivate) return Opened.BROKEN;
        if (isOpen()) return Opened.YES;
        byte[] plain = null;
        byte[] inner = null;
        try {
            if (!exists()) {
                SecretKey outer = keystoreKey(true);
                inner = new byte[32];
                new SecureRandom().nextBytes(inner);
                byte[] locked = encrypt(outer, inner);
                if (!Core.vaultOpen("")) return Opened.BROKEN;
                key = inner;
                inner = null;
                wrapped = locked;
                save();
                stay(USED);
                return Opened.YES;
            }
            byte[] locked;
            byte[] entries;
            try (DataInputStream in = new DataInputStream(file().openRead())) {
                if (in.readInt() != FORMAT) return Opened.BROKEN;
                locked = part(in, 1000);
                entries = part(in, 64_000_000);
            }
            SecretKey outer = keystoreKey(false);
            if (outer == null) return Opened.LOST;
            inner = decrypt(outer, locked);
            plain = decrypt(new SecretKeySpec(inner, "AES"), entries);
            if (!Core.vaultOpen(new String(plain, StandardCharsets.UTF_8))) return Opened.BROKEN;
            key = inner;
            inner = null;
            wrapped = locked;
            stay(USED);
            return Opened.YES;
        } catch (UserNotAuthenticatedException e) {
            return Opened.ASK;
        } catch (KeyPermanentlyInvalidatedException e) {
            return Opened.LOST;
        } catch (GeneralSecurityException | IOException | RuntimeException e) {
            // Without its message, which could hold something from the file.
            android.util.Log.e("Tidelight", "The vault does not open: " + e.getClass().getSimpleName());
            return Opened.BROKEN;
        } finally {
            if (plain != null) Arrays.fill(plain, (byte) 0);
            if (inner != null) Arrays.fill(inner, (byte) 0);
        }
    }

    /** Writes the entries, encrypted. The old file stays until the new one is complete. */
    static void save() throws IOException {
        if (key == null) throw new IOException("The vault is closed");
        byte[] plain = Core.vaultText().getBytes(StandardCharsets.UTF_8);
        AtomicFile file = file();
        FileOutputStream out = null;
        try {
            byte[] entries = encrypt(new SecretKeySpec(key, "AES"), plain);
            ByteArrayOutputStream all = new ByteArrayOutputStream();
            DataOutputStream data = new DataOutputStream(all);
            data.writeInt(FORMAT);
            data.writeInt(wrapped.length);
            data.write(wrapped);
            data.writeInt(entries.length);
            data.write(entries);
            out = file.startWrite();
            out.write(all.toByteArray());
            file.finishWrite(out);
        } catch (GeneralSecurityException e) {
            throw new IOException("The vault could not be encrypted");
        } catch (IOException e) {
            if (out != null) file.failWrite(out);
            throw e;
        } finally {
            Arrays.fill(plain, (byte) 0);
        }
    }

    /** Takes everything away, also the key, so that no copy of the file can ever be read. */
    static void delete() {
        close();
        file().delete();
        try {
            keystore().deleteEntry(ALIAS);
        } catch (GeneralSecurityException | IOException ignored) {
            // The file is gone either way.
        }
    }

    private static KeyStore keystore() throws GeneralSecurityException, IOException {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        return store;
    }

    private static SecretKey keystoreKey(boolean make) throws GeneralSecurityException, IOException {
        SecretKey found = (SecretKey) keystore().getKey(ALIAS, null);
        if (!make) return found;
        // Without a file an old key is of no use, and it may be one that Android made invalid.
        if (found != null) keystore().deleteEntry(ALIAS);
        KeyGenParameterSpec.Builder wanted = new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setUserAuthenticationRequired(true);
        if (Build.VERSION.SDK_INT >= 30) {
            wanted.setUserAuthenticationParameters(15, KeyProperties.AUTH_DEVICE_CREDENTIAL | KeyProperties.AUTH_BIOMETRIC_STRONG);
        } else {
            wanted.setUserAuthenticationValidityDurationSeconds(15);
        }
        KeyGenerator maker = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        maker.init(wanted.build());
        return maker.generateKey();
    }

    private static byte[] encrypt(SecretKey with, byte[] plain) throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        // It picks a new random start value each time; never the same one twice for a key.
        cipher.init(Cipher.ENCRYPT_MODE, with);
        byte[] start = cipher.getIV();
        cipher.updateAAD(PURPOSE);
        byte[] secret = cipher.doFinal(plain);
        byte[] all = new byte[1 + start.length + secret.length];
        all[0] = (byte) start.length;
        System.arraycopy(start, 0, all, 1, start.length);
        System.arraycopy(secret, 0, all, 1 + start.length, secret.length);
        return all;
    }

    private static byte[] decrypt(SecretKey with, byte[] all) throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        if (all.length < 13 || all[0] != 12) throw new GeneralSecurityException("Not from here");
        cipher.init(Cipher.DECRYPT_MODE, with, new GCMParameterSpec(128, all, 1, 12));
        cipher.updateAAD(PURPOSE);
        return cipher.doFinal(all, 13, all.length - 13);
    }

    private static byte[] part(DataInputStream in, int most) throws IOException {
        int length = in.readInt();
        if (length < 0 || length > most) throw new IOException("Not from here");
        byte[] bytes = new byte[length];
        in.readFully(bytes);
        return bytes;
    }
}
