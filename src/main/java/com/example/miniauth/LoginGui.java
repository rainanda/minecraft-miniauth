package com.example.miniauth;

import eu.pb4.sgui.api.elements.GuiElementBuilder;
import eu.pb4.sgui.api.gui.AnvilInputGui;
import net.minecraft.item.Items;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;

/** GUI anvil untuk mengetik password. Teks yang diketik terlihat jelas (tidak tersamar). */
public class LoginGui extends AnvilInputGui {
    private final AuthSession session;

    public LoginGui(ServerPlayerEntity player, AuthSession session, int minLength) {
        super(player, false);
        this.session = session;

        String title;
        String hint;
        switch (session.phase) {
            case REGISTER_FIRST:
                title = "Daftar: buat password";
                hint = "Ketik password baru (min " + minLength + " karakter)";
                break;
            case REGISTER_CONFIRM:
                title = "Daftar: ulangi password";
                hint = "Ketik password yang sama sekali lagi";
                break;
            default:
                title = "Login: masukkan password";
                hint = "Ketik password akunmu";
                break;
        }

        setTitle(Text.literal(title));
        setDefaultInputValue("");
        setSlot(1, new GuiElementBuilder(Items.PAPER)
                .setName(Text.literal(hint).formatted(Formatting.YELLOW))
                .addLoreLine(Text.literal("Setelah mengetik, klik tombol hijau di kanan.").formatted(Formatting.GRAY)));
    }

    @Override
    public void onInput(String input) {
        super.onInput(input);
        if (input == null || input.isBlank()) {
            clearSlot(2);
            return;
        }
        setSlot(2, new GuiElementBuilder(Items.LIME_CONCRETE)
                .setName(Text.literal("Konfirmasi").formatted(Formatting.GREEN))
                .setCallback((index, type, action) -> MiniAuthMod.submit(getPlayer(), session, getInput())));
    }
}
