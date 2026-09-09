import { useCallback, useState } from 'react';
import type { AreaGeneral, SolicitudRespuesta } from '../api/tipos';
import { useSesion } from '../auth/SesionContexto';
import { SeleccionArea } from './SeleccionArea';
import { FormularioSolicitud } from './FormularioSolicitud';
import { Confirmacion } from './Confirmacion';
import { Historial } from './Historial';
import { Administracion } from './Administracion';
import { Bandeja, type ClaveBandeja } from './Bandeja';
import { BarreraDeError } from '../componentes/BarreraDeError';
import { NavegacionLateral, type ClaveModulo } from '../componentes/NavegacionLateral';

/**
 * Contenedor de la aplicacion autenticada.
 *
 * La navegacion es por modulos, no por pantallas sueltas. Solicitar un anticipo y rendirlo son
 * dos trabajos distintos, los hacen personas distintas y en momentos distintos, asi que
 * comparten la barra lateral pero no el recorrido: dentro de 'solicitud' hay tres pasos
 * encadenados (area, formulario, confirmacion) y ese encadenamiento vive aqui, no en la barra.
 *
 * Las casillas del flujo documental (costos, mesa de partes, contabilidad) se declaran en
 * MODULOS y aparecen solas cuando el perfil trae el rol correspondiente.
 */

type PasoSolicitud = 'seleccion' | 'formulario' | 'confirmacion';

interface AreaElegida {
  general: AreaGeneral;
  etiqueta: string;
  claveAprobacion: string;
}

export function Principal() {
  const { perfil, salir } = useSesion();

  const [modulo, setModulo] = useState<ClaveModulo>('solicitud');
  const [paso, setPaso] = useState<PasoSolicitud>('seleccion');
  const [area, setArea] = useState<AreaElegida | null>(null);
  const [ultimaRespuesta, setUltimaRespuesta] = useState<SolicitudRespuesta | null>(null);
  const [menuAbierto, setMenuAbierto] = useState(false);
  // Forzar el remontaje del selector hace que vuelva a consultar la elegibilidad: tras
  // registrar una solicitud el estado de bloqueo puede haber cambiado.
  const [revision, setRevision] = useState(0);

  const irAlInicioDeSolicitud = useCallback(() => {
    setModulo('solicitud');
    setPaso('seleccion');
    setRevision((r) => r + 1);
  }, []);

  const irAModulo = useCallback((clave: ClaveModulo) => {
    setModulo(clave);
    if (clave === 'solicitud') {
      setPaso('seleccion');
      setRevision((r) => r + 1);
    }
  }, []);

  return (
    <div className="aplicacion">
      <header className="barra-superior">
        <div className="marca-zona">
          <button
            type="button"
            className="boton-menu"
            aria-label="Mostrar u ocultar los módulos"
            aria-expanded={menuAbierto}
            onClick={() => setMenuAbierto((a) => !a)}
          >
            ☰
          </button>
          <button
            type="button"
            className="marca marca-boton"
            onClick={irAlInicioDeSolicitud}
            title="Volver al inicio"
          >
            <strong>PayControl</strong>
            <span>DP World Logistics</span>
          </button>
        </div>

        <div className="usuario">
          {area && modulo === 'solicitud' && paso !== 'seleccion' && (
            <span className="etiqueta-area">
              {area.general.etiqueta}
              {area.etiqueta !== area.general.etiqueta ? ` · ${area.etiqueta}` : ''}
            </span>
          )}
          <span>{perfil?.nombre ?? perfil?.email}</span>
          {perfil?.esAdmin && <span className="etiqueta-rol">Administrador</span>}
          <button type="button" className="boton boton-texto" onClick={() => void salir()}>
            Salir
          </button>
        </div>
      </header>

      <div className="cuerpo">
        <NavegacionLateral
          perfil={perfil ?? null}
          activo={modulo}
          alElegir={irAModulo}
          abierta={menuAbierto}
          alCerrar={() => setMenuAbierto(false)}
        />

        {/* La barrera se reinicia al cambiar de modulo: la clave hace que React la remonte, de
            modo que un fallo en una pantalla no deja marcada a la siguiente. */}
        <main className="contenido">
          <BarreraDeError key={modulo} alVolver={irAlInicioDeSolicitud}>
            {modulo === 'solicitud' && paso === 'seleccion' && (
              <SeleccionArea
                key={revision}
                alContinuar={(general, etiqueta, claveAprobacion) => {
                  setArea({ general, etiqueta, claveAprobacion });
                  setPaso('formulario');
                }}
                alVerHistorial={() => setModulo('historial')}
              />
            )}

            {modulo === 'solicitud' && paso === 'formulario' && area && (
              <FormularioSolicitud
                areaGeneral={area.general}
                areaEtiqueta={area.etiqueta}
                claveAprobacion={area.claveAprobacion}
                alRegistrar={(respuesta) => {
                  setUltimaRespuesta(respuesta);
                  setPaso('confirmacion');
                }}
                alCancelar={irAlInicioDeSolicitud}
              />
            )}

            {modulo === 'solicitud' && paso === 'confirmacion' && ultimaRespuesta && (
              <Confirmacion
                respuesta={ultimaRespuesta}
                alNuevaSolicitud={() => setPaso('formulario')}
                alVerHistorial={() => setModulo('historial')}
              />
            )}

            {modulo === 'historial' && <Historial alVolver={irAlInicioDeSolicitud} />}

            {modulo === 'administracion' && <Administracion alVolver={irAlInicioDeSolicitud} />}

            {(modulo === 'costos' || modulo === 'mesa-partes' || modulo === 'contabilidad') && (
              <Bandeja clave={modulo as ClaveBandeja} />
            )}
          </BarreraDeError>
        </main>
      </div>
    </div>
  );
}
