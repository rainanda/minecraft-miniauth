package com.example.miniauth;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;

import java.nio.file.Files;
import java.nio.file.Path;

/** Konfigurasi di config/miniauth.json (dibuat/dilengkapi otomatis). */
public class Config {
    /** Matikan untuk menonaktifkan seluruh sistem login (darurat). */
    public boolean enabled = true;
    /** Pemain yang tidak login dalam waktu ini akan di-kick. */
    public int loginTimeoutSeconds = 60;
    /** Jumlah password salah sebelum di-kick dan nama dikunci sementara. */
    public int maxAttempts = 5;
    public int lockoutMinutes = 10;
    /** Panjang password minimal (maksimal 50 karena batas kolom anvil). */
    public int minPasswordLength = 6;
    /** Semakin besar semakin kuat, tapi semakin lama proses cek password. */
    public int pbkdf2Iterations = 120000;

    public static Config load() {
        Path path = FabricLoader.getInstance().getConfigDir().resolve("miniauth.json");
        Gson gson = new GsonBuilder().setPrettyPrinting().create();
        try {
            Config config = null;
            if (Files.exists(path)) {
                config = gson.fromJson(Files.readString(path), Config.class);
            }
            if (config == null) {
                config = new Config();
            }
            config.minPasswordLength = Math.max(1, Math.min(50, config.minPasswordLength));
            config.pbkdf2Iterations = Math.max(10000, config.pbkdf2Iterations);
            Files.writeString(path, gson.toJson(config));
            return config;
        } catch (Exception e) {
            MiniAuthMod.LOGGER.error("Gagal membaca config miniauth.json", e);
            return new Config();
        }
    }
}
