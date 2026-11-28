package com.example.miniauth;

import net.minecraft.server.network.ServerPlayerEntity;

import java.util.UUID;

/** Status login satu pemain yang belum terautentikasi. */
public class AuthSession {
    public enum Phase { LOGIN, REGISTER_FIRST, REGISTER_CONFIRM }

    public final UUID uuid;
    public final String nameKey;
    public final double x, y, z;
    public final float yaw, pitch;

    public Phase phase;
    public int ticks;
    public int attempts;
    public boolean busy;
    public String firstPassword;
    public LoginGui gui;

    public AuthSession(ServerPlayerEntity player, String nameKey, Phase phase) {
        this.uuid = player.getUuid();
        this.nameKey = nameKey;
        this.phase = phase;
        this.x = player.getX();
        this.y = player.getY();
        this.z = player.getZ();
        this.yaw = player.getYaw();
        this.pitch = player.getPitch();
    }
}
