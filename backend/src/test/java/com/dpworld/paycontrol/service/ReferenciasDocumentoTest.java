package com.dpworld.paycontrol.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * El BL y el BK se escriben a mano, sin formato fijo. De como se parten depende la busqueda del
 * Integral y la comprobacion de las facturas contra el anticipo.
 */
class ReferenciasDocumentoTest {

    private static List<String> documentos(String principal, String secundaria) {
        return ReferenciasDocumento.analizar(principal, secundaria).stream()
                .flatMap(s -> s.documentos().stream())
                .map(ReferenciasDocumento.Documento::referencia)
                .toList();
    }

    @Test
    @DisplayName("Varios documentos unidos con guiones se separan")
    void guionesEntreDocumentos() {
        assertThat(documentos("2335351750-6462053350-6462053340", null))
                .containsExactly("2335351750", "6462053350", "6462053340");
    }

    @Test
    @DisplayName("Un guion que es parte del documento no lo parte")
    void guionDelPropioDocumento() {
        assertThat(documentos("074-45871685", null)).containsExactly("074-45871685");
    }

    @Test
    @DisplayName("Separadores habituales: espacios, comas y « - »")
    void separadores() {
        assertThat(documentos("MEDU1234567, HLCU7654321 - ONEY9988776", null))
                .containsExactly("MEDU1234567", "HLCU7654321", "ONEY9988776");
    }

    @Test
    @DisplayName("El BL copiado en la columna del BK se busca una sola vez")
    void repetidoEnAmbas() {
        assertThat(ReferenciasDocumento.contarDocumentos("MEDU1234567", "MEDU1234567")).isEqualTo(1);
    }

    @Test
    @DisplayName("«No aplica» y vacios no son documentos")
    void sinDato() {
        assertThat(ReferenciasDocumento.contarDocumentos("No aplica", null)).isZero();
        assertThat(ReferenciasDocumento.contarDocumentos(null, "")).isZero();
    }

    @Test
    @DisplayName("Un BL con prefijo de naviera se prueba tambien sin el, despues del completo")
    void varianteSinPrefijo() {
        ReferenciasDocumento.Documento d = ReferenciasDocumento.analizar("COSU6505538830", null).get(0).documentos().get(0);
        assertThat(d.variantes()).startsWith("COSU6505538830").contains("6505538830");
    }

    @Test
    @DisplayName("Integrales de un texto, sin repetir y en orden")
    void integrales() {
        assertThat(ReferenciasDocumento.integrales("I26-488647 - e26-487071 - I26-488647"))
                .containsExactly("I26-488647", "E26-487071");
        assertThat(ReferenciasDocumento.integrales(null)).isEmpty();
    }
}
