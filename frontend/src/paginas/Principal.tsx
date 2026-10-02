import { useCallback, useState } from 'react';
import type { AreaGeneral, SolicitudRespuesta } from '../api/tipos';
import { useSesion } from '../auth/SesionContexto';
import { SeleccionArea } from './SeleccionArea';
import { FormularioSolicitud } from './FormularioSolicitud';
import { Confirmacion } from './Confirmacion';
import { Historial } from './Historial';
import { Administracion } from './Administracion';
import { Tablero } from './Tablero';
import { CorreosRegistro } from './CorreosRegistro';
import { Catalogos } from './Catalogos';
import { Bandeja, type ClaveBandeja } from './Bandeja';
import { BarreraDeError } from '../componentes/BarreraDeError';
import { AvisoPendientes } from '../componentes/AvisoPendientes';
import { NavegacionLateral, grupoDe, type ClaveModulo } from '../componentes/NavegacionLateral';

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

  const irAModulo = useCallback(
    (clave: ClaveModulo) => {
      setModulo(clave);
      // Un formulario a medio llenar se conserva: quien sale a registrar un beneficiario o un
      // cliente vuelve a encontrarlo tal como lo dejó. Para empezar otro está «Cancelar».
      if (clave === 'solicitud' && paso !== 'formulario') {
        setPaso('seleccion');
        setRevision((r) => r + 1);
      }
    },
    [paso],
  );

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
          {/* Solo en los módulos de Anticipos, que son los de quien rinde; en Flujo documental y
              Sistema se trabaja sobre anticipos de otros y el aviso sobra. Tampoco en Historial,
              que ya lo enseña todo. */}
          {grupoDe(modulo) === 'Anticipos' && modulo !== 'historial' && (
            <AvisoPendientes alIrAHistorial={() => irAModulo('historial')} />
          )}
          {/* Fuera de la barrera con clave de módulo y oculto en vez de desmontado: cambiar de
              módulo no debe borrar lo que ya se escribió. */}
          {paso === 'formulario' && area && (
            <div hidden={modulo !== 'solicitud'}>
              <BarreraDeError key="formulario" alVolver={irAlInicioDeSolicitud}>
                <FormularioSolicitud
                  key={`${area.general.clave}-${area.etiqueta}-${revision}`}
                  areaGeneral={area.general}
                  areaEtiqueta={area.etiqueta}
                  claveAprobacion={area.claveAprobacion}
                  alRegistrar={(respuesta) => {
                    setUltimaRespuesta(respuesta);
                    setPaso('confirmacion');
                  }}
                  alCancelar={irAlInicioDeSolicitud}
                  alIrACatalogos={() => setModulo('catalogos')}
                />
              </BarreraDeError>
            </div>
          )}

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

            {modulo === 'solicitud' && paso === 'confirmacion' && ultimaRespuesta && (
              <Confirmacion
                respuesta={ultimaRespuesta}
                alNuevaSolicitud={() => setPaso('formulario')}
                alVerHistorial={() => setModulo('historial')}
              />
            )}

            {modulo === 'historial' && <Historial alVolver={irAlInicioDeSolicitud} />}

            {modulo === 'catalogos' && <Catalogos />}

            {modulo === 'tablero' && <Tablero />}
            {modulo === 'correos' && <CorreosRegistro />}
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
