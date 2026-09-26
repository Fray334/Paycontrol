package com.dpworld.paycontrol.web;

import com.dpworld.paycontrol.security.AuthenticatedUser;
import com.dpworld.paycontrol.security.ClientIp;
import com.dpworld.paycontrol.security.TurnstileVerifier;
import com.dpworld.paycontrol.service.EnvioDirectoService;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/** Envio a Costos, a mano, de un anticipo directo que ya tiene el PDF de contabilidad. */
@RestController
@RequestMapping("/api/v1/anticipos/{anticipoId}")
public class EnvioDirectoController {

    private final EnvioDirectoService envios;
    private final TurnstileVerifier turnstile;

    public EnvioDirectoController(EnvioDirectoService envios, TurnstileVerifier turnstile) {
        this.envios = envios;
        this.turnstile = turnstile;
    }

    @PostMapping(value = "/enviar-costos", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Map<String, Object> enviar(@PathVariable long anticipoId,
                                      @RequestParam("comentario") String comentario,
                                      @RequestParam(value = "archivos", required = false) List<MultipartFile> archivos,
                                      @RequestHeader(value = "X-Turnstile-Token", required = false) String turnstileToken,
                                      @AuthenticationPrincipal AuthenticatedUser usuario,
                                      HttpServletRequest request) {
        turnstile.exigir(turnstileToken, ClientIp.of(request));
        envios.enviarAMano(anticipoId, comentario, archivos, usuario);
        return Map.of("estado", "Enviado a costos");
    }
}
