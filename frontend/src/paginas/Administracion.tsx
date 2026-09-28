import { useCallback, useEffect, useState } from 'react';
import { api, ErrorApi } from '../api/cliente';
import type {
  AdminDeArea,
  AdminGeneral,
  EstadoCredencial,
  RolAsignado,
  EstadoSincronizacion,
  RespuestaAlias,
  ReglaAprobador,
  ResultadoResolucion,
  ResultadoSincronizacion,
  UsuarioDirectorio,
} from '../api/tipos';
import { BuscadorPersona } from '../componentes/BuscadorPersona';
import { PanelIntegrales } from '../componentes/PanelIntegrales';
import { PanelHistorico } from '../componentes/PanelHistorico';
import { PanelAvisos } from '../componentes/PanelAvisos';
import { PanelParticiones } from '../componentes/PanelParticiones';
import { PanelAccesos } from '../componentes/PanelAccesos';

/**
 * Panel de administracion.
 *
 * Reune lo que en la version anterior exigia editar el flujo de Power Automate y volver a
 * publicarlo: quien aprueba cada area, y con que tramos de importe. Ahora son datos que un
 * administrador cambia sin ayuda tecnica.
 *
 * La pieza que evita el error mas caro es la columna de estado: un aprobador cuyo correo no
 * se resuelve en SharePoint no da ningun error al guardarlo, simplemente desaparece de la
 * cadena cuando llega una solicitud. Aqui se ve antes de que pase.
 */

type Pestana = 'aprobadores' | 'accesos' | 'identidad' | 'sincronizacion' | 'historico' | 'avisos' | 'particiones';

export function Administracion({ alVolver }: { alVolver: () => void }) {
  const [pestana, setPestana] = useState<Pestana>('aprobadores');

  return (
    <div className="administracion">
      <div className="cabecera-formulario">
        <div>
          <h2>Administración</h2>
          <p className="texto-ayuda">Configuración de aprobadores y estado de la sincronización.</p>
        </div>
        <button type="button" className="boton boton-texto" onClick={alVolver}>
          Volver
        </button>
      </div>

      <nav className="pestanas" role="tablist">
        <button
          type="button"
          role="tab"
          aria-selected={pestana === 'aprobadores'}
          className={`pestana${pestana === 'aprobadores' ? ' activa' : ''}`}
          onClick={() => setPestana('aprobadores')}
        >
          Aprobadores
        </button>
        <button
          type="button"
          role="tab"
          aria-selected={pestana === 'accesos'}
          className={`pestana${pestana === 'accesos' ? ' activa' : ''}`}
          onClick={() => setPestana('accesos')}
        >
          Accesos
        </button>
        <button
          type="button"
          role="tab"
          aria-selected={pestana === 'identidad'}
          className={`pestana${pestana === 'identidad' ? ' activa' : ''}`}
          onClick={() => setPestana('identidad')}
        >
          Identidad y permisos
        </button>
        <button
          type="button"
          role="tab"
          aria-selected={pestana === 'sincronizacion'}
          className={`pestana${pestana === 'sincronizacion' ? ' activa' : ''}`}
          onClick={() => setPestana('sincronizacion')}
        >
          Sincronización
        </button>
        <button
          type="button"
          role="tab"
          aria-selected={pestana === 'historico'}
          className={`pestana${pestana === 'historico' ? ' activa' : ''}`}
          onClick={() => setPestana('historico')}
        >
          Histórico
        </button>
        <button
          type="button"
          role="tab"
          aria-selected={pestana === 'avisos'}
          className={`pestana${pestana === 'avisos' ? ' activa' : ''}`}
          onClick={() => setPestana('avisos')}
        >
          Avisos
        </button>
        <button
          type="button"
          role="tab"
          aria-selected={pestana === 'particiones'}
          className={`pestana${pestana === 'particiones' ? ' activa' : ''}`}
          onClick={() => setPestana('particiones')}
        >
          Particiones
        </button>
      </nav>

      {pestana === 'aprobadores' && <PanelAprobadores />}
      {pestana === 'accesos' && <PanelAccesos />}
      {pestana === 'identidad' && <PanelIdentidad />}
      {pestana === 'sincronizacion' && <PanelSincronizacion />}
      {pestana === 'historico' && <PanelHistorico />}
      {pestana === 'avisos' && <PanelAvisos />}
      {pestana === 'particiones' && <PanelParticiones />}
    </div>
  );
}

// =====================================================================================
// Aprobadores
// =====================================================================================

function PanelAprobadores() {
  const [reglas, setReglas] = useState<ReglaAprobador[]>([]);
  const [areas, setAreas] = useState<string[]>([]);
  const [cargando, setCargando] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [aviso, setAviso] = useState<string | null>(null);
  const [verificando, setVerificando] = useState(false);

  const recargar = useCallback(async () => {
    try {
      const lista = await api.get<ReglaAprobador[]>('/api/v1/admin/aprobadores');
      setReglas(lista);
      setError(null);
    } catch (e) {
      setError(e instanceof ErrorApi ? e.message : 'No se pudieron cargar los aprobadores.');
    } finally {
      setCargando(false);
    }
  }, []);

  useEffect(() => {
    void recargar();
  }, [recargar]);

  // Las areas de aprobacion salen del catalogo, no de una lista escrita aqui: si manana se
  // agrega un area en SharePoint, aparece sola.
  //
  // En una sola peticion a proposito. Armarla pidiendo las subareas de cada area general
  // lanzaba seis llamadas en abanico cuyo unico fin era quedarse con un campo repetido, y
  // como el efecto las cancela al desmontarse, en desarrollo se veian todas fallidas y la
  // lista quedaba vacia sin que nadie se enterase: el `catch` las daba por buenas.
  useEffect(() => {
    const control = new AbortController();
    api
      .get<string[]>('/api/v1/catalogos/areas-aprobacion', control.signal)
      .then(setAreas)
      .catch((e) => {
        if ((e as Error).name === 'AbortError') return;
        setAreas([]);
        setError('No se pudo cargar la lista de áreas.');
      });
    return () => control.abort();
  }, []);

  async function verificar() {
    setVerificando(true);
    setAviso(null);
    try {
      const r = await api.post<{ correcto: boolean; sinResolver: ReglaAprobador[] }>(
        '/api/v1/admin/aprobadores/verificar',
      );
      setAviso(
        r.correcto
          ? 'Todos los aprobadores activos se resuelven correctamente en SharePoint.'
          : `${r.sinResolver.length} aprobador(es) no se pueden resolver: ${r.sinResolver
              .map((x) => x.email)
              .join(', ')}. No llegarán a la cadena de aprobación.`,
      );
      await recargar();
    } catch (e) {
      setError(e instanceof ErrorApi ? e.message : 'No se pudo verificar.');
    } finally {
      setVerificando(false);
    }
  }

  const porArea = new Map<string, ReglaAprobador[]>();
  for (const r of reglas) {
    const lista = porArea.get(r.areaClave) ?? [];
    lista.push(r);
    porArea.set(r.areaClave, lista);
  }

  const sinResolver = reglas.filter((r) => r.activo && r.lookupId == null).length;

  return (
    <>
      {error && (
        <div className="aviso aviso-error" role="alert">
          {error}
        </div>
      )}
      {aviso && (
        <div className={`aviso ${aviso.includes('no se pueden') ? 'aviso-bloqueo' : 'aviso-ok'}`}>
          {aviso}
        </div>
      )}

      <FormularioAprobador areas={areas} alGuardar={recargar} alFallar={setError} />

      <div className="barra-acciones">
        <span className="texto-ayuda">
          {sinResolver > 0
            ? `${sinResolver} aprobador(es) sin identificador de SharePoint.`
            : 'Todos los aprobadores tienen identificador.'}
        </span>
        <button
          type="button"
          className="boton boton-secundario"
          onClick={() => void verificar()}
          disabled={verificando}
        >
          {verificando ? 'Verificando…' : 'Verificar en SharePoint'}
        </button>
      </div>

      {cargando ? (
        <div className="cargando">Cargando aprobadores…</div>
      ) : (
        [...porArea.entries()].map(([area, lista]) => {
          const activos = lista.filter((r) => r.activo);
          return (
            <section key={area} className="tarjeta bloque-area">
              <h3>{area}</h3>

              {/* La cadena real, tal como quedará en la columna Aprobadores. Verla escrita
                  evita el error de configurar bien cada fila y mal el conjunto. */}
              <div className="cadena">
                <span className="eslabon eslabon-fijo" title="Sale del catálogo de ejecutivos">
                  Ejecutivo del solicitante
                </span>
                {activos.map((r) => (
                  <span key={r.id} className="eslabon">
                    {r.email.split('@')[0]}
                  </span>
                ))}
                {activos.length === 0 && (
                  <span className="texto-ayuda">Sin aprobadores configurados.</span>
                )}
              </div>
              <p className="texto-ayuda nota-jerarquia">
                Se llena de izquierda a derecha. El primero es el de menor jerarquía y el
                último el de mayor.
              </p>

              <div className="contenedor-tabla">
                <table className="tabla-historial">
                  <thead>
                    <tr>
                      <th scope="col">Jerarquía</th>
                      <th scope="col">Aprobador</th>
                      <th scope="col">Desde</th>
                      <th scope="col">Hasta</th>
                      <th scope="col">Estado</th>
                      <th scope="col">Acciones</th>
                    </tr>
                  </thead>
                  <tbody>
                    {lista.map((r, indice) => (
                      <FilaAprobador
                        key={r.id}
                        regla={r}
                        posicion={indice + 1}
                        total={lista.length}
                        alCambiar={recargar}
                        alFallar={setError}
                      />
                    ))}
                  </tbody>
                </table>
              </div>
            </section>
          );
        })
      )}
    </>
  );
}

function FilaAprobador({
  regla,
  posicion,
  total,
  alCambiar,
  alFallar,
}: {
  regla: ReglaAprobador;
  posicion: number;
  total: number;
  alCambiar: () => Promise<void>;
  alFallar: (mensaje: string) => void;
}) {
  const [ocupado, setOcupado] = useState(false);
  const [sustituyendo, setSustituyendo] = useState(false);

  async function accion(fn: () => Promise<unknown>) {
    setOcupado(true);
    try {
      await fn();
      await alCambiar();
    } catch (e) {
      alFallar(e instanceof ErrorApi ? e.message : 'No se pudo aplicar el cambio.');
    } finally {
      setOcupado(false);
    }
  }

  if (sustituyendo) {
    return (
      <tr className="fila-sustitucion">
        <td colSpan={6}>
          <div className="sustitucion">
            <div>
              <strong>Sustituir a {regla.email}</strong>
              <p className="texto-ayuda">
                Conserva su posición {posicion} de {total} en {regla.areaClave} y su tramo de
                importe. Es lo que corresponde a una ausencia temporal.
              </p>
            </div>
            <BuscadorPersona
              marcador="Buscar al reemplazo…"
              alElegir={(p) => {
                if (!p.direccion) {
                  alFallar('Esa cuenta no tiene un correo utilizable.');
                  return;
                }
                setSustituyendo(false);
                void accion(() =>
                  api.post(`/api/v1/admin/aprobadores/${regla.id}/reemplazar`, {
                    email: p.direccion,
                  }),
                );
              }}
            />
            <button
              type="button"
              className="boton boton-texto"
              onClick={() => setSustituyendo(false)}
            >
              Cancelar
            </button>
          </div>
        </td>
      </tr>
    );
  }

  return (
    <tr className={regla.activo ? undefined : 'fila-inactiva'}>
      <td className="celda-jerarquia">
        <span className="posicion">{posicion}</span>
        {posicion === 1 && total > 1 && <span className="buscador-detalle"> menor</span>}
        {posicion === total && total > 1 && <span className="buscador-detalle"> mayor</span>}
      </td>
      <td>{regla.email}</td>
      {/* Comparar con `== null`, no con `=== null`: el backend omite del JSON las
          propiedades nulas, asi que un campo vacio no llega como null sino ausente. */}
      <td className="celda-importe">{(regla.importeMin ?? 0).toFixed(2)}</td>
      <td className="celda-importe">
        {regla.importeMax == null ? 'Sin límite' : regla.importeMax.toFixed(2)}
      </td>
      <td>
        {!regla.activo ? (
          <span className="chip">Inactivo</span>
        ) : regla.lookupId == null ? (
          <span className="chip chip-pendiente" title="No llegará a la cadena de aprobación">
            Sin resolver
          </span>
        ) : (
          <span className="chip chip-ok" title={`LookupId ${regla.lookupId}`}>
            id {regla.lookupId}
          </span>
        )}
      </td>
      <td>
        <div className="acciones-fila">
          <button
            type="button"
            className="boton-mover"
            title="Subir en la tabla: pasa a MENOR jerarquía, aprueba antes"
            aria-label={`Mover a ${regla.email} a menor jerarquía`}
            disabled={ocupado || posicion === 1}
            onClick={() =>
              void accion(() =>
                api.post(`/api/v1/admin/aprobadores/${regla.id}/mover?direccion=bajar`),
              )
            }
          >
            ↑
          </button>
          <button
            type="button"
            className="boton-mover"
            title="Bajar en la tabla: pasa a MAYOR jerarquía, aprueba después"
            aria-label={`Mover a ${regla.email} a mayor jerarquía`}
            disabled={ocupado || posicion === total}
            onClick={() =>
              void accion(() =>
                api.post(`/api/v1/admin/aprobadores/${regla.id}/mover?direccion=subir`),
              )
            }
          >
            ↓
          </button>

          <button
            type="button"
            className="boton boton-texto"
            disabled={ocupado}
            onClick={() => setSustituyendo(true)}
          >
            Sustituir
          </button>

          <button
            type="button"
            className="boton boton-texto"
            disabled={ocupado}
            onClick={() =>
              void accion(() =>
                api.post(`/api/v1/admin/aprobadores/${regla.id}`, { activo: !regla.activo }),
              )
            }
          >
            {regla.activo ? 'Desactivar' : 'Activar'}
          </button>
          <button
            type="button"
            className="boton boton-texto peligro"
            disabled={ocupado}
            onClick={() => {
              if (!confirm(`¿Quitar a ${regla.email} de ${regla.areaClave}?`)) return;
              void accion(() => api.borrar(`/api/v1/admin/aprobadores/${regla.id}`));
            }}
          >
            Quitar
          </button>
        </div>
      </td>
    </tr>
  );
}

function FormularioAprobador({
  areas,
  alGuardar,
  alFallar,
}: {
  areas: string[];
  alGuardar: () => Promise<void>;
  alFallar: (mensaje: string) => void;
}) {
  const [persona, setPersona] = useState<UsuarioDirectorio | null>(null);
  const [area, setArea] = useState('');
  const [minimo, setMinimo] = useState('0');
  const [maximo, setMaximo] = useState('');
  const [guardando, setGuardando] = useState(false);

  const listo = persona != null && persona.direccion != null && area !== '';

  async function guardar(evento: React.FormEvent) {
    evento.preventDefault();
    if (!listo || !persona?.direccion) return;
    setGuardando(true);
    try {
      await api.post('/api/v1/admin/aprobadores', {
        areaClave: area,
        email: persona.direccion,
        importeMin: Number(minimo || '0'),
        importeMax: maximo.trim() === '' ? null : Number(maximo),
      });
      setPersona(null);
      setMinimo('0');
      setMaximo('');
      await alGuardar();
    } catch (e) {
      alFallar(e instanceof ErrorApi ? e.message : 'No se pudo agregar el aprobador.');
    } finally {
      setGuardando(false);
    }
  }

  return (
    <form className="tarjeta formulario-aprobador" onSubmit={guardar}>
      <h3>Agregar aprobador</h3>
      <p className="texto-ayuda">
        La persona se busca en el directorio corporativo, así que la lista siempre está al día.
        Su identificador de SharePoint se resuelve solo la primera vez que se use.
      </p>

      <div className="rejilla-campos">
        <div className="campo campo-ancho">
          <label>Persona</label>
          {persona ? (
            <div className="persona-elegida">
              <span>
                <strong>{persona.nombre}</strong>
                {persona.puesto && <span className="buscador-detalle"> · {persona.puesto}</span>}
                <br />
                <span className="buscador-detalle">{persona.direccion}</span>
              </span>
              <button type="button" className="boton boton-texto" onClick={() => setPersona(null)}>
                Cambiar
              </button>
            </div>
          ) : (
            <BuscadorPersona alElegir={setPersona} deshabilitado={guardando} />
          )}
          {persona && !persona.habilitado && (
            <span className="mensaje-error">
              Esta cuenta está deshabilitada. No podrá aprobar mientras siga así.
            </span>
          )}
          {persona && !persona.direccion && (
            <span className="mensaje-error">
              Esta cuenta no tiene correo ni UPN utilizable; no se puede usar como aprobador.
            </span>
          )}
        </div>

        <div className="campo">
          <label htmlFor="a-area">Área</label>
          <select id="a-area" value={area} onChange={(e) => setArea(e.target.value)} required>
            <option value="">Seleccione…</option>
            {areas.map((a) => (
              <option key={a} value={a}>
                {a}
              </option>
            ))}
          </select>
        </div>

        <div className="campo">
          <label htmlFor="a-min">Desde (importe)</label>
          <input
            id="a-min"
            type="number"
            min="0"
            step="0.01"
            value={minimo}
            onChange={(e) => setMinimo(e.target.value)}
          />
        </div>

        <div className="campo">
          <label htmlFor="a-max">Hasta (importe)</label>
          <input
            id="a-max"
            type="number"
            min="0"
            step="0.01"
            value={maximo}
            placeholder="Sin límite"
            onChange={(e) => setMaximo(e.target.value)}
          />
          <span className="texto-ayuda">Vacío = aprueba cualquier importe.</span>
        </div>
      </div>

      <button type="submit" className="boton boton-primario" disabled={!listo || guardando}>
        {guardando ? 'Agregando…' : 'Agregar aprobador'}
      </button>
    </form>
  );
}

// =====================================================================================
// Identidad y permisos
// =====================================================================================

/**
 * Alias de identidad y administradores de área.
 *
 * El alias resuelve un problema invisible: la misma persona tiene dos direcciones — la de
 * inicio de sesión (`eramirezq@pe.dpworld.com`) y la que SharePoint guarda en sus columnas de
 * persona (`eduardo.ramirezq@dpworld.com`) — y sin relacionarlas el ejecutivo no puede rendir
 * los anticipos que se piden a su nombre.
 */
function PanelIdentidad() {
  const [datos, setDatos] = useState<RespuestaAlias | null>(null);
  const [admins, setAdmins] = useState<AdminDeArea[]>([]);
  const [generales, setGenerales] = useState<AdminGeneral[]>([]);
  const [rolesFlujo, setRolesFlujo] = useState<RolAsignado[]>([]);
  const [areas, setAreas] = useState<string[]>([]);
  const [error, setError] = useState<string | null>(null);
  const [aviso, setAviso] = useState<string | null>(null);
  const [ocupado, setOcupado] = useState(false);
  const [soloPendientes, setSoloPendientes] = useState(false);

  const cargar = useCallback(async () => {
    setError(null);
    try {
      const [alias, listaAdmins, listaGenerales, listaRoles, listaAreas] = await Promise.all([
        api.get<RespuestaAlias>(`/api/v1/admin/identidad/alias?soloPendientes=${soloPendientes}`),
        api.get<AdminDeArea[]>('/api/v1/admin/identidad/admins-area'),
        api.get<AdminGeneral[]>('/api/v1/admin/identidad/admins-generales'),
        api.get<RolAsignado[]>('/api/v1/admin/identidad/roles'),
        api.get<string[]>('/api/v1/catalogos/areas-aprobacion'),
      ]);
      setDatos(alias);
      setAdmins(listaAdmins);
      setGenerales(listaGenerales);
      setRolesFlujo(listaRoles);
      setAreas(listaAreas);
    } catch (e) {
      setError(e instanceof ErrorApi ? e.message : 'No se pudo cargar la identidad.');
    }
  }, [soloPendientes]);

  useEffect(() => {
    void cargar();
  }, [cargar]);

  async function resolver() {
    setOcupado(true);
    setError(null);
    setAviso(null);
    try {
      const r = await api.post<ResultadoResolucion>('/api/v1/admin/identidad/resolver', {});
      setAviso(
        `${r.porGraph} resueltos por el directorio, ${r.porHistorico} confirmados por el ` +
          `histórico, ${r.sinVerificar} sin verificar de ${r.total}.`,
      );
      await cargar();
    } catch (e) {
      setError(e instanceof ErrorApi ? e.message : 'No se pudo resolver.');
    } finally {
      setOcupado(false);
    }
  }

  async function confirmar(emailLogin: string, emailClaims: string, nombre: string | null) {
    setError(null);
    try {
      await api.post('/api/v1/admin/identidad/alias', {
        emailLogin,
        emailClaims,
        nombre,
        nota: 'Confirmado desde el panel',
      });
      await cargar();
    } catch (e) {
      setError(e instanceof ErrorApi ? e.message : 'No se pudo confirmar.');
    }
  }

  const sinVerificar = (datos?.alias ?? []).filter((a) => !a.verificado);

  return (
    <section className="tarjeta bloque-area">
      {error && (
        <div className="aviso aviso-error" role="alert">
          {error}
        </div>
      )}
      {aviso && <div className="aviso aviso-ok">{aviso}</div>}

      <div className="barra-acciones">
        <div>
          <h3>Alias de identidad</h3>
          <p className="texto-ayuda">
            Cada persona usa dos direcciones: una para entrar a la aplicación y otra en las
            columnas de persona de SharePoint. Este cruce es lo que permite que un ejecutivo
            rinda los anticipos pedidos a su nombre.
          </p>
        </div>
        <button
          type="button"
          className="boton boton-secundario"
          disabled={ocupado}
          onClick={() => void resolver()}
        >
          {ocupado ? 'Resolviendo…' : 'Resolver ahora'}
        </button>
      </div>

      {sinVerificar.length > 0 && (
        <div className="aviso aviso-bloqueo">
          <strong>
            {sinVerificar.length} alias sin verificar: esas personas no pueden rendir lo suyo.
          </strong>
          <p className="texto-ayuda">
            El directorio no las encontró, así que la dirección de abajo está deducida del patrón
            del correo y podría ser de otra persona. Confírmelas solo si son correctas.
          </p>
        </div>
      )}

      <label className="casilla">
        <input
          type="checkbox"
          checked={soloPendientes}
          onChange={(e) => setSoloPendientes(e.target.checked)}
        />
        Ver solo los que faltan por verificar
      </label>

      <table className="tabla-historial">
        <thead>
          <tr>
            <th>Ejecutivo</th>
            <th>Inicio de sesión</th>
            <th>SharePoint</th>
            <th>Origen</th>
            <th />
          </tr>
        </thead>
        <tbody>
          {(datos?.alias ?? []).map((a) => (
            <tr key={a.emailLogin} className={a.verificado ? undefined : 'fila-atencion'}>
              <td>{a.nombre ?? '—'}</td>
              <td className="celda-correo">{a.emailLogin}</td>
              <td className="celda-correo">{a.emailClaims}</td>
              <td>
                <span className={`chip ${a.verificado ? 'chip-ok' : 'chip-pendiente'}`}>
                  {ETIQUETA_ORIGEN[a.origen]}
                </span>
              </td>
              <td>
                {!a.verificado && (
                  <button
                    type="button"
                    className="boton boton-texto"
                    onClick={() => void confirmar(a.emailLogin, a.emailClaims, a.nombre)}
                  >
                    Confirmar
                  </button>
                )}
              </td>
            </tr>
          ))}
          {(datos?.alias ?? []).length === 0 && (
            <tr>
              <td colSpan={5} className="texto-ayuda">
                Sin alias. Pulse «Resolver ahora».
              </td>
            </tr>
          )}
        </tbody>
      </table>

      {datos && datos.ejecutivosSinAlias.length > 0 && (
        <p className="texto-ayuda">
          Sin alias verificado: {datos.ejecutivosSinAlias.join(', ')}
        </p>
      )}

      <FormularioAdminArea areas={areas} alGuardar={cargar} />

      <table className="tabla-historial">
        <thead>
          <tr>
            <th>Administrador de área</th>
            <th>Área</th>
            <th />
          </tr>
        </thead>
        <tbody>
          {admins
            .filter((a) => a.activo)
            .map((a) => (
              <tr key={a.id}>
                <td className="celda-correo">{a.email}</td>
                <td>{a.areaClave}</td>
                <td>
                  <button
                    type="button"
                    className="boton boton-texto peligro"
                    onClick={() => {
                      void api
                        .borrar(`/api/v1/admin/identidad/admins-area/${a.id}`)
                        .then(cargar)
                        .catch((e) =>
                          setError(e instanceof ErrorApi ? e.message : 'No se pudo quitar.'),
                        );
                    }}
                  >
                    Quitar
                  </button>
                </td>
              </tr>
            ))}
          {admins.filter((a) => a.activo).length === 0 && (
            <tr>
              <td colSpan={3} className="texto-ayuda">
                Sin administradores de área. Solo el administrador general ve todo.
              </td>
            </tr>
          )}
        </tbody>
      </table>
      <FormularioRolFlujo alGuardar={cargar} />

      <table className="tabla-historial">
        <thead>
          <tr>
            <th>Rol del flujo documental</th>
            <th>Área</th>
            <th />
          </tr>
        </thead>
        <tbody>
          {rolesFlujo
            .filter((r) => r.activo)
            .map((r) => (
              <tr key={r.id}>
                <td className="celda-correo">{r.email}</td>
                <td>{ETIQUETA_ROL[r.rol] ?? r.rol}</td>
                <td>
                  <button
                    type="button"
                    className="boton boton-texto peligro"
                    onClick={() => {
                      void api
                        .borrar(`/api/v1/admin/identidad/roles/${r.id}`)
                        .then(cargar)
                        .catch((e) =>
                          setError(e instanceof ErrorApi ? e.message : 'No se pudo retirar.'),
                        );
                    }}
                  >
                    Retirar
                  </button>
                </td>
              </tr>
            ))}
          {rolesFlujo.filter((r) => r.activo).length === 0 && (
            <tr>
              <td colSpan={3} className="texto-ayuda">
                Nadie tiene un rol asignado todavía. Los administradores generales ven las tres
                bandejas y el tablero.
              </td>
            </tr>
          )}
        </tbody>
      </table>

      <FormularioAdminGeneral alGuardar={cargar} />

      <table className="tabla-historial">
        <thead>
          <tr>
            <th>Administrador general</th>
            <th>Origen</th>
            <th />
          </tr>
        </thead>
        <tbody>
          {generales.map((a) => (
            <tr key={a.email}>
              <td className="celda-correo">{a.email}</td>
              <td>
                <span className={`chip ${a.deArranque ? 'chip-ok' : ''}`}>
                  {a.deArranque ? 'Configuración del servidor' : `Otorgado por ${a.creadoPor}`}
                </span>
              </td>
              <td>
                {a.deArranque ? (
                  <span className="texto-ayuda" title="Es la vía de recuperación del sistema">
                    No revocable
                  </span>
                ) : (
                  <button
                    type="button"
                    className="boton boton-texto peligro"
                    onClick={() => {
                      void api
                        .borrar(
                          `/api/v1/admin/identidad/admins-generales?email=${encodeURIComponent(a.email)}`,
                        )
                        .then(cargar)
                        .catch((e) =>
                          setError(e instanceof ErrorApi ? e.message : 'No se pudo revocar.'),
                        );
                    }}
                  >
                    Revocar
                  </button>
                )}
              </td>
            </tr>
          ))}
        </tbody>
      </table>
      <p className="texto-ayuda">
        Los administradores de <strong>ADMIN_EMAILS</strong> no se pueden revocar desde aquí a
        propósito: si alguien deja la lista vacía por error, siguen siendo la forma de entrar sin
        tocar el servidor. Nadie puede revocarse el rol a sí mismo.
      </p>
    </section>
  );
}

const ETIQUETA_ROL: Record<string, string> = {
  COSTOS: 'Costos',
  MESA_PARTES: 'Mesa de Partes',
  CONTABILIDAD: 'Contabilidad',
  TABLERO: 'Pendientes por rendir (solo lectura)',
};

/**
 * Alta de un rol de bandeja.
 *
 * El alcance por área no se elige aquí: lo fija `rol_alcance` en la base. Costos solo ve
 * «Costos» y «Servicios Logísticos Integrales»; las otras dos áreas son transversales.
 */
function FormularioRolFlujo({ alGuardar }: { alGuardar: () => Promise<void> }) {
  const [persona, setPersona] = useState<UsuarioDirectorio | null>(null);
  const [rol, setRol] = useState('COSTOS');
  const [error, setError] = useState<string | null>(null);
  const [guardando, setGuardando] = useState(false);

  async function enviar(evento: React.FormEvent) {
    evento.preventDefault();
    if (!persona?.direccion) return;
    setGuardando(true);
    setError(null);
    try {
      await api.post('/api/v1/admin/identidad/roles', { email: persona.direccion, rol });
      setPersona(null);
      await alGuardar();
    } catch (e) {
      setError(e instanceof ErrorApi ? e.message : 'No se pudo asignar el rol.');
    } finally {
      setGuardando(false);
    }
  }

  return (
    <form onSubmit={enviar} className="tarjeta bloque-area">
      <h3>Roles</h3>
      <p className="texto-ayuda">
        Los tres primeros dan acceso a su bandeja del flujo documental; un administrador general
        las ve todas sin figurar aquí. «Pendientes por rendir» solo abre el tablero de jefatura,
        que es de lectura: no mueve expedientes ni toca anticipos. Los administradores de área ya
        lo tienen, limitado a su área.
      </p>
      {error && (
        <div className="aviso aviso-error" role="alert">
          {error}
        </div>
      )}
      <div className="acciones-fila">
        {persona ? (
          <span className="chip">
            {persona.nombre} · {persona.direccion}
            <button type="button" className="boton boton-texto" onClick={() => setPersona(null)}>
              cambiar
            </button>
          </span>
        ) : (
          <BuscadorPersona alElegir={setPersona} />
        )}
        <select value={rol} onChange={(e) => setRol(e.target.value)} aria-label="Rol">
          {Object.entries(ETIQUETA_ROL).map(([valor, etiqueta]) => (
            <option key={valor} value={valor}>
              {etiqueta}
            </option>
          ))}
        </select>
        <button type="submit" className="boton boton-primario" disabled={!persona || guardando}>
          Asignar
        </button>
      </div>
    </form>
  );
}

function FormularioAdminGeneral({ alGuardar }: { alGuardar: () => Promise<void> }) {
  const [persona, setPersona] = useState<UsuarioDirectorio | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [guardando, setGuardando] = useState(false);

  async function enviar(evento: React.FormEvent) {
    evento.preventDefault();
    if (!persona?.direccion) return;
    setGuardando(true);
    setError(null);
    try {
      await api.post('/api/v1/admin/identidad/admins-generales', {
        email: persona.direccion,
        nota: `Otorgado desde el panel a ${persona.nombre ?? persona.direccion}`,
      });
      setPersona(null);
      await alGuardar();
    } catch (e) {
      setError(e instanceof ErrorApi ? e.message : 'No se pudo otorgar.');
    } finally {
      setGuardando(false);
    }
  }

  return (
    <form onSubmit={enviar} className="tarjeta bloque-area">
      <h3>Administradores generales</h3>
      <p className="texto-ayuda">
        Ven todos los anticipos y pueden rendir o justificar cualquiera. Solo un administrador
        general puede otorgar este rol.
      </p>
      {error && (
        <div className="aviso aviso-error" role="alert">
          {error}
        </div>
      )}
      <div className="acciones-fila">
        {persona ? (
          <span className="chip">
            {persona.nombre} · {persona.direccion}
            <button type="button" className="boton boton-texto" onClick={() => setPersona(null)}>
              cambiar
            </button>
          </span>
        ) : (
          <BuscadorPersona alElegir={setPersona} />
        )}
        <button type="submit" className="boton boton-primario" disabled={!persona || guardando}>
          Otorgar
        </button>
      </div>
    </form>
  );
}

const ETIQUETA_ORIGEN: Record<string, string> = {
  GRAPH: 'Directorio',
  HISTORICO: 'Histórico',
  DERIVADO: 'Sin verificar',
  MANUAL: 'Manual',
};

function FormularioAdminArea({
  areas,
  alGuardar,
}: {
  areas: string[];
  alGuardar: () => Promise<void>;
}) {
  const [persona, setPersona] = useState<UsuarioDirectorio | null>(null);
  const [area, setArea] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [guardando, setGuardando] = useState(false);

  async function enviar(evento: React.FormEvent) {
    evento.preventDefault();
    if (!persona?.direccion || !area) return;
    setGuardando(true);
    setError(null);
    try {
      await api.post('/api/v1/admin/identidad/admins-area', {
        email: persona.direccion,
        areaClave: area,
      });
      setPersona(null);
      setArea('');
      await alGuardar();
    } catch (e) {
      setError(e instanceof ErrorApi ? e.message : 'No se pudo guardar.');
    } finally {
      setGuardando(false);
    }
  }

  return (
    <form onSubmit={enviar} className="tarjeta bloque-area">
      <h3>Administradores de área</h3>
      <p className="texto-ayuda">
        Ven todo el historial de su área y pueden rendir o justificar cualquier anticipo de ella.
        Es lo que evita que un área quede parada cuando quien tramitó un anticipo no está.
      </p>
      {error && (
        <div className="aviso aviso-error" role="alert">
          {error}
        </div>
      )}
      <div className="acciones-fila">
        {persona ? (
          <span className="chip">
            {persona.nombre} · {persona.direccion}
            <button type="button" className="boton boton-texto" onClick={() => setPersona(null)}>
              cambiar
            </button>
          </span>
        ) : (
          <BuscadorPersona alElegir={setPersona} />
        )}
        <select value={area} onChange={(e) => setArea(e.target.value)}>
          <option value="">Área…</option>
          {areas.map((a) => (
            <option key={a} value={a}>
              {a}
            </option>
          ))}
        </select>
        <button
          type="submit"
          className="boton boton-primario"
          disabled={!persona || !area || guardando}
        >
          Añadir
        </button>
      </div>
    </form>
  );
}

// =====================================================================================
// Sincronizacion
// =====================================================================================

const OPERACIONES = [
  {
    clave: 'incremental',
    etiqueta: 'Traer cambios',
    ayuda: 'Solo lo que cambió desde la última pasada. Es lo que corre solo cada 5 minutos.',
  },
  {
    clave: 'backfill',
    etiqueta: 'Reconciliar todo',
    ayuda: 'Compara la lista entera y retira del espejo lo que ya no existe. Corre solo cada noche.',
  },
  {
    clave: 'ejecutivos',
    etiqueta: 'Catálogos',
    ayuda: 'Relee ahora la lista de cuentas bancarias entera. Sola, cada 5 minutos, solo trae lo que cambió.',
  },
  {
    clave: 'usuarios',
    etiqueta: 'Usuarios de sitio',
    ayuda: 'Identificadores de persona de ambos sitios de SharePoint. Corre sola cada 10 minutos.',
  },
] as const;

function PanelSincronizacion() {
  const [estado, setEstado] = useState<EstadoSincronizacion[]>([]);
  const [credenciales, setCredenciales] = useState<EstadoCredencial[]>([]);
  const [enCurso, setEnCurso] = useState<string | null>(null);
  const [resultado, setResultado] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);

  const recargar = useCallback(async () => {
    try {
      const [sync, creds] = await Promise.all([
        api.get<EstadoSincronizacion[]>('/api/v1/admin/sincronizacion/estado'),
        api.get<EstadoCredencial[]>('/api/v1/admin/credenciales'),
      ]);
      setEstado(sync);
      setCredenciales(creds);
    } catch {
      setEstado([]);
      setCredenciales([]);
    }
  }, []);

  useEffect(() => {
    void recargar();
  }, [recargar]);

  async function ejecutar(operacion: string) {
    setEnCurso(operacion);
    setResultado(null);
    setError(null);
    try {
      const r = await api.post<ResultadoSincronizacion>(
        `/api/v1/admin/sincronizacion/${operacion}`,
      );
      setResultado(
        `${r.operacion}: ${r.procesados} elemento(s) procesado(s).` +
          (r.detalle ? ` ${r.detalle}` : ''),
      );
      await recargar();
    } catch (e) {
      setError(e instanceof ErrorApi ? e.message : 'La sincronización falló.');
    } finally {
      setEnCurso(null);
    }
  }

  return (
    <>
      {error && (
        <div className="aviso aviso-error" role="alert">
          {error}
        </div>
      )}
      {resultado && <div className="aviso aviso-ok">{resultado}</div>}

      {credenciales.some((c) => c.requiereReautorizacion) && (
        <div className="aviso aviso-bloqueo" role="alert">
          <strong>
            Hay credenciales de Microsoft revocadas:{' '}
            {credenciales
              .filter((c) => c.requiereReautorizacion)
              .map((c) => c.audiencia)
              .join(', ')}
            .
          </strong>
          <p className="texto-ayuda">
            Todo lo que depende de esas audiencias está caído aunque el resto funcione. Hay que
            volver a autorizar la aplicación y poner el refresh token nuevo en el archivo{' '}
            <code>.env</code>; al reiniciar, el backend lo adopta.
          </p>
        </div>
      )}

      <div className="tarjeta">
        <h3>Credenciales de Microsoft</h3>
        <div className="contenedor-tabla">
          <table className="tabla-historial">
            <thead>
              <tr>
                <th scope="col">Audiencia</th>
                <th scope="col">Estado</th>
                <th scope="col">Última renovación</th>
                <th scope="col">Último error</th>
              </tr>
            </thead>
            <tbody>
              {credenciales.map((c) => (
                <tr key={c.audiencia} className={c.correcta ? undefined : 'fila-atencion'}>
                  <td>{c.audiencia}</td>
                  <td>
                    <span className={`chip ${c.correcta ? 'chip-ok' : 'chip-anulado'}`}>
                      {c.correcta ? 'Correcta' : 'Requiere reautorización'}
                    </span>
                  </td>
                  <td>{c.actualizadoEn ? new Date(c.actualizadoEn).toLocaleString('es-PE') : '—'}</td>
                  <td className="texto-ayuda">{c.ultimoError ?? '—'}</td>
                </tr>
              ))}
              {credenciales.length === 0 && (
                <tr>
                  <td colSpan={4} className="sin-resultados">
                    Sin credenciales registradas.
                  </td>
                </tr>
              )}
            </tbody>
          </table>
        </div>
      </div>

      <div className="tarjeta">
        <h3>Estado</h3>
        <div className="contenedor-tabla">
          <table className="tabla-historial">
            <thead>
              <tr>
                <th scope="col">Origen</th>
                <th scope="col">Última ejecución</th>
                <th scope="col">En el espejo ahora</th>
                <th scope="col" title="Suma de todas las pasadas, no cuántos hay">
                  Procesados (acumulado)
                </th>
                <th scope="col">Consulta incremental</th>
                <th scope="col">Último error</th>
              </tr>
            </thead>
            <tbody>
              {estado.length === 0 && (
                <tr>
                  <td colSpan={6} className="sin-resultados">
                    Sin información de sincronización.
                  </td>
                </tr>
              )}
              {estado.map((e) => (
                <tr key={e.clave}>
                  <td>{e.clave}</td>
                  <td>{formatearMomento(e.ultimaEjecucion)}</td>
                  <td>{e.contenido}</td>
                  <td className="celda-importe">
                    {(e.procesadosAcumulado ?? 0).toLocaleString('es-PE')}
                  </td>
                  <td>
                    {/* Marcar como carencia algo que ese origen no usa hacía leer un
                        problema donde no lo hay. */}
                    {!e.usaDelta ? (
                      <span className="chip" title="Esta lista se relee entera en cada pasada">
                        No aplica
                      </span>
                    ) : e.tieneDelta ? (
                      <span className="chip chip-ok">Activa</span>
                    ) : (
                      <span className="chip chip-pendiente">Sin punto de partida</span>
                    )}
                  </td>
                  <td>{e.ultimoError ?? '—'}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>

        <p className="texto-ayuda nota-automatica">
          Anticipos y catálogos se revisan solos cada 5 minutos y los usuarios de sitio cada 10;
          cada madrugada se reconcilia la lista de anticipos completa y se buscan los Integrales
          que faltan. Los botones de abajo solo adelantan una pasada.
        </p>
      </div>

      <PanelIntegrales />

      <div className="tarjeta">
        <h3>Ejecutar ahora</h3>
        <div className="rejilla-operaciones">
          {OPERACIONES.map((o) => (
            <div key={o.clave} className="operacion">
              <button
                type="button"
                className="boton boton-secundario"
                disabled={enCurso !== null}
                onClick={() => void ejecutar(o.clave)}
              >
                {enCurso === o.clave ? 'Ejecutando…' : o.etiqueta}
              </button>
              <span className="texto-ayuda">{o.ayuda}</span>
            </div>
          ))}
        </div>
      </div>
    </>
  );
}

function formatearMomento(iso: string | null): string {
  if (!iso) return 'Nunca';
  const fecha = new Date(iso);
  if (Number.isNaN(fecha.getTime())) return '—';
  return fecha.toLocaleString('es-PE', {
    dateStyle: 'short',
    timeStyle: 'short',
    timeZone: 'America/Lima',
  });
}
