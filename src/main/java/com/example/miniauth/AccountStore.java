package com.example.miniauth;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.io.Reader;
import java.lang.reflect.Type;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Menyimpan akun (username -> hash password PBKDF2 + salt) di file JSON. Password asli tidak pernah disimpan. */
public class AccountStore {
    private static final int SALT_BYTES = 16;
    private static final int KEY_BITS = 256;

    public static class Account {
        public String salt;
        public String hash;
        public int iterations;
        public long created;
        public long lastLogin;
    }

    private final Path file;
    private final int iterations;
    private final Map<String, Account> accounts = new ConcurrentHashMap<>();
    private final Gson gson = new GsonBuilder().setPrettyPrinting().create();
    private final SecureRandom random = new SecureRandom();

    public AccountStore(Path file, int iterations) {
        this.file = file;
        this.iterations = iterations;
        load();
    }

    private void load() {
        try {
            if (Files.exists(file)) {
                try (Reader reader = Files.newBufferedReader(file)) {
                    Type type = new TypeToken<Map<String, Account>>() {}.getType();
                    Map<String, Account> loaded = gson.fromJson(reader, type);
                    if (loaded != null) {
                        accounts.putAll(loaded);
                    }
                }
            }
        } catch (Exception e) {
            // Gagal membaca = JANGAN lanjut dengan data kosong, supaya akun tidak tertimpa
            throw new IllegalStateException("Gagal membaca " + file + ": " + e, e);
        }
    }

    public boolean has(String key) {
        return accounts.containsKey(key);
    }

    public int count() {
        return accounts.size();
    }

    /** Aman dipanggil dari thread lain; menghitung hash cukup berat. */
    public boolean verify(String key, String password) {
        Account account = accounts.get(key);
        if (account == null) {
            return false;
        }
        byte[] expected = Base64.getDecoder().decode(account.hash);
        byte[] actual = pbkdf2(password.toCharArray(), Base64.getDecoder().decode(account.salt), account.iterations);
        boolean ok = MessageDigest.isEqual(expected, actual);
        if (ok) {
            account.lastLogin = System.currentTimeMillis();
            save();
        }
        return ok;
    }

    /** Return false kalau nama sudah terdaftar. */
    public synchronized boolean register(String key, String password) {
        if (accounts.containsKey(key)) {
            return false;
        }
        byte[] salt = new byte[SALT_BYTES];
        random.nextBytes(salt);
        Account account = new Account();
        account.salt = Base64.getEncoder().encodeToString(salt);
        account.iterations = iterations;
        account.hash = Base64.getEncoder().encodeToString(pbkdf2(password.toCharArray(), salt, iterations));
        account.created = System.currentTimeMillis();
        account.lastLogin = account.created;
        accounts.put(key, account);
        save();
        return true;
    }

    public synchronized boolean remove(String key) {
        boolean removed = accounts.remove(key) != null;
        if (removed) {
            save();
        }
        return removed;
    }

    private synchronized void save() {
        try {
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.writeString(tmp, gson.toJson(new HashMap<>(accounts)));
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (Exception atomicFailed) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Exception e) {
            MiniAuthMod.LOGGER.error("Gagal menyimpan akun: {}", e.toString());
        }
    }

    private static byte[] pbkdf2(char[] password, byte[] salt, int iterations) {
        PBEKeySpec spec = new PBEKeySpec(password, salt, iterations, KEY_BITS);
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        } finally {
            spec.clearPassword();
        }
    }
}
