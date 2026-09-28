package com.dpworld.paycontrol.web;

import com.dpworld.paycontrol.security.FirebaseTokenVerifier;
import com.dpworld.paycontrol.security.TokenVerifier;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Estado publico del servicio, sin autenticar.
 *
 * <p>Existe por un fallo real de diagnostico: cuando el proveedor de identidad no arranca,
 * el backend rechaza todos los tokens y la interfaz mostraba "su cuenta no esta habilitada",
 * que apunta al usuario cuando el problema es del servidor. Con este endpoint el frontend
 * puede distinguir "no tienes permiso" de "la autenticacion no esta operativa".
 *
 * <p>No expone version, ni configuracion, ni nada que ayude a un atacante: solo si el
 * proveedor de identidad responde.
 */
@RestController
@RequestMapping("/api/v1/publico")
public class EstadoController {

    private final TokenVerifier tokenVerifier;

    public EstadoController(TokenVerifier tokenVerifier) {
        this.tokenVerifier = tokenVerifier;
    }

    @GetMapping("/estado")
    public Map<String, Object> estado() {
        boolean operativa = !(tokenVerifier instanceof FirebaseTokenVerifier firebase)
                || firebase.operativo();

        Map<String, Object> respuesta = new LinkedHashMap<>();
        respuesta.put("autenticacionOperativa", operativa);
        respuesta.put("proveedor", tokenVerifier.providerName());
        // Hora del servidor, para el contador del codigo TOTP: el navegador puede ir desfasado
        // (el equipo de pruebas iba 7 s atrasado sin sincronizar) y el telefono no.
        respuesta.put("ahora", System.currentTimeMillis());
        if (!operativa) {
            respuesta.put(
                    "mensaje",
                    "El servicio de autenticación no está configurado en el servidor. "
                            + "Avise al equipo técnico; no es un problema de su cuenta.");
        }
        return respuesta;
    }
}
