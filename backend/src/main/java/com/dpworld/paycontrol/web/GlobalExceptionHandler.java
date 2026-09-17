package com.dpworld.paycontrol.web;

import com.dpworld.paycontrol.graph.GraphException;
import com.dpworld.paycontrol.security.AuditService;
import com.dpworld.paycontrol.security.TurnstileVerifier;
import com.dpworld.paycontrol.service.BloqueoService;
import com.dpworld.paycontrol.service.ReglaNegocioException;
import jakarta.validation.ConstraintViolationException;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * Traduce excepciones a respuestas JSON.
 *
 * <p>Criterio: el cliente recibe lo justo para corregir su peticion y nada sobre el interior
 * del sistema. Los detalles tecnicos (mensajes de Microsoft, SQL, trazas) se quedan en el
 * log, referenciados por el identificador de peticion que si se devuelve. Esto responde al
 * hallazgo del informe sobre respuestas que revelaban comportamiento interno.
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    private final AuditService audit;

    public GlobalExceptionHandler(AuditService audit) {
        this.audit = audit;
    }

    private Map<String, Object> cuerpo(String error, String mensaje) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", error);
        body.put("mensaje", mensaje);
        String requestId = MDC.get("requestId");
        if (requestId != null) {
            body.put("requestId", requestId);
        }
        return body;
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Map<String, Object>> validacion(MethodArgumentNotValidException ex) {
        Map<String, String> campos = new LinkedHashMap<>();
        ex.getBindingResult().getFieldErrors()
                .forEach(e -> campos.putIfAbsent(e.getField(), e.getDefaultMessage()));

        Map<String, Object> body = cuerpo("datos_invalidos", "Revise los campos marcados");
        body.put("campos", campos);
        return ResponseEntity.badRequest().body(body);
    }

    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<Map<String, Object>> restriccion(ConstraintViolationException ex) {
        return ResponseEntity.badRequest().body(cuerpo("datos_invalidos", "Parámetros no válidos"));
    }

    @ExceptionHandler(ReglaNegocioException.class)
    public ResponseEntity<Map<String, Object>> reglaNegocio(ReglaNegocioException ex) {
        Map<String, Object> body = cuerpo("regla_negocio", ex.getMessage());
        if (ex.campo() != null) {
            body.put("campo", ex.campo());
        }
        return ResponseEntity.badRequest().body(body);
    }

    @ExceptionHandler(BloqueoService.UsuarioBloqueadoException.class)
    public ResponseEntity<Map<String, Object>> bloqueado(BloqueoService.UsuarioBloqueadoException ex) {
        Map<String, Object> body = cuerpo("usuario_bloqueado", ex.estado().mensaje());
        body.put("estado", ex.estado());
        return ResponseEntity.status(HttpStatus.CONFLICT).body(body);
    }

    @ExceptionHandler(TurnstileVerifier.CaptchaInvalidoException.class)
    public ResponseEntity<Map<String, Object>> captcha(TurnstileVerifier.CaptchaInvalidoException ex) {
        return ResponseEntity.badRequest().body(cuerpo("captcha_invalido", ex.getMessage()));
    }

    @ExceptionHandler(GraphException.class)
    public ResponseEntity<Map<String, Object>> graph(GraphException ex) {
        // El mensaje de Microsoft puede incluir identificadores internos: se registra, no se expone.
        log.error("Fallo de integracion con Microsoft (status {}): {}", ex.statusCode(), ex.getMessage());
        audit.error(null, "INTEGRACION_MICROSOFT", null,
                Map.of("status", ex.statusCode(), "detalle", String.valueOf(ex.getMessage())));

        // Que el elemento ya no exista no es una averia. Decirlo por su nombre evita que alguien
        // reporte una falla del sistema cuando lo unico que pasa es que borraron el anticipo y
        // su pantalla quedo abierta con datos de hace un rato.
        if (ex.esElementoInexistente()) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(cuerpo("ya_no_existe",
                    "Este anticipo ya no existe en SharePoint. Actualice la página: es probable "
                    + "que alguien lo haya eliminado mientras usted lo tenía abierto."));
        }

        String mensaje = ex.esReintentable()
                ? "El servicio de Microsoft no está disponible en este momento. Intente nuevamente en unos minutos."
                : "No se pudo completar la operación contra SharePoint. El equipo técnico ya fue notificado.";
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(cuerpo("integracion_no_disponible", mensaje));
    }

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<Map<String, Object>> estadoInvalido(IllegalStateException ex) {
        log.error("Estado invalido: {}", ex.getMessage(), ex);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(cuerpo("error_interno", "Ocurrió un problema al procesar la solicitud."));
    }

    /**
     * Ruta inexistente.
     *
     * <p>Sin este manejador la recoge el catch-all de abajo y se convierte en un 500 con
     * "Ocurrió un problema al procesar la solicitud". El efecto practico es que pedir un
     * endpoint que todavia no existe —tipicamente, un backend sin reiniciar tras desplegar—
     * parece un fallo del servidor, y se busca el error en la logica en vez de en el despliegue.
     */
    @ExceptionHandler({NoHandlerFoundException.class, NoResourceFoundException.class})
    public ResponseEntity<Map<String, Object>> noEncontrado(Exception ex) {
        log.warn("Ruta no encontrada: {}", ex.getMessage());
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(cuerpo("no_encontrado", "La operación solicitada no existe en este servidor."));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, Object>> generico(Exception ex) {
        log.error("Error no controlado", ex);
        audit.error(null, "ERROR_NO_CONTROLADO", null,
                Map.of("tipo", ex.getClass().getSimpleName()));
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(cuerpo("error_interno", "Ocurrió un problema al procesar la solicitud."));
    }
}
