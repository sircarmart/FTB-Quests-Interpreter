package com.curimz.ftbqinterpreter.core.service;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class NoopTranslatorTest {

    @Test
    void returnsInputUnchanged() {
        Translator t = new NoopTranslator();
        t.setLocale("es_mx");
        assertEquals("&6Hello&r world", t.translateOrQueue("&6Hello&r world"));
    }
}
