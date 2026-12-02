package com.curimz.ftbqinterpreter.core.service;

/** Placeholder used until WP2 lands: returns every string unchanged. */
public final class NoopTranslator implements Translator {

    @Override
    public String translateOrQueue(String raw) {
        return raw;
    }

    @Override
    public void setLocale(String minecraftLocale) {
    }

    @Override
    public void setOnTranslationsReady(Runnable listener) {
    }

    @Override
    public void shutdown() {
    }
}
