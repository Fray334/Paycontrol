import { useEffect, useMemo, useState } from 'react';
import { api, ErrorApi } from '../api/cliente';
import type { EstadoCuenta, FilaAcceso, PanelAccesos as DatosPanel } from '../api/tipos';

type Filtro = 'todos' | 'agencias' | 'internos' | 'sin_cuenta' | 'desactivados';

const ETIQUETA_CUENTA: Record<EstadoCuenta, { texto: string; clase: string; ayuda: string }> = {
  SIN_CUENTA: { texto: 'Sin cuenta', clase: 'chip-neutro', ayuda: 'Todavía no pidió el enlace ni se le envió.' },
  SIN_CONTRASENA: {
    texto: 'Sin contraseña',
    clase: 'chip-pendiente',
    ayuda: 'Se creó la cuenta y se envió el enlace, pero aún no definió su contraseña.',
  },
  SIN_SEGUNDO_FACTOR: {
    texto: 'Sin segundo factor',
    clase: 'chip-pendiente',
    ayuda: 'Tiene contraseña; al entrar se le pedirá configurar la verificación en dos pasos.',
  },
  ACTIVA: { texto: 'Activa', clase: 'chip-ok', ayuda: 'Contraseña y segundo factor configurados.' },
  DESHABILITADA: { texto: 'Deshabilitada', clase: 'chip-error', ayuda: 'Deshabilitada en la consola de Firebase.' },
};

const RESULTADO_ENLACE: Record<string, string> = {
  PENDIENTE: 'enviándose',
  ENVIADO: 'enviado',
  NO_AUTORIZADO: 'pedido sin autorización',
  LIMITE: 'rechazado por límite',
  FALLO: 'falló el envío',
};

function fecha(iso: string | null): string {
  return iso ? new Date(iso).toLocaleString('es-PE', { dateStyle: 'short', timeStyle: 'short' }) : '—';
}

/**
 * Lista blanca de acceso (F6). Quien no está aquí no entra, se compruebe su dominio o no: las
 * agencias de aduana llegan con correos de cualquier proveedor. El personal de DP World que ya usa
 * el sistema entra solo (fuente automática); el resto lo autoriza un administrador.
 */
export function PanelAccesos() {
  const [datos, setDatos] = useState<DatosPanel | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [aviso, setAviso] = useState<string | null>(null);
  const [filtro, setFiltro] = useState<Filtro>('todos');
  const [busqueda, setBusqueda] = useState('');
  const [ocupado, setOcupado] = useState<string | null>(null);
  const [desactivando, setDesactivando] = useState<string | null>(null);
  const [motivo, setMotivo] = useState('');
  const [prefijado, setPrefijado] = useState<string>('');

  async function cargar() {
    try {
      setDatos(await api.get<DatosPanel>('/api/v1/admin/accesos'));
      setError(null);
    } catch (e) {
      setError(e instanceof ErrorApi ? e.message : 'No se pudo cargar la lista de acceso.');
    }
  }

  useEffect(() => {
    void cargar();
  }, []);

  async function accion(email: string, ruta: string, exito: string, cuerpo: Record<string, unknown> = {}) {
    setOcupado(email + ruta);
    setAviso(null);
    setError(null);
    try {
      await api.post(`/api/v1/admin/accesos/${ruta}`, { email, ...cuerpo });
      setAviso(exito);
      setDesactivando(null);
      setMotivo('');
      await cargar();
    } catch (e) {
      setError(e instanceof ErrorApi ? e.message : 'No se pudo completar la operación.');
    } finally {
      setOcupado(null);
    }
  }

  const filas = useMemo(() => {
    if (!datos) return [];
    const q = busqueda.trim().toLowerCase();
    return datos.filas.filter((f) => {
      if (filtro === 'agencias' && (f.tipo !== 'AGENCIA' || !f.activo)) return false;
      if (filtro === 'internos' && (f.tipo !== 'INTERNO' || !f.activo)) return false;
      if (filtro === 'sin_cuenta' && (f.cuenta !== 'SIN_CUENTA' || !f.activo)) return false;
      if (filtro === 'desactivados' && f.activo) return false;
      if (filtro === 'todos' && !f.activo) return false;
      return !q || f.email.includes(q) || (f.organizacion ?? '').toLowerCase().includes(q);
    });
  }, [datos, filtro, busqueda]);

  const cuenta = (predicado: (f: FilaAcceso) => boolean) => datos?.filas.filter(predicado).length ?? 0;
  const filtros: { clave: Filtro; texto: string; n: number }[] = [
    { clave: 'todos', texto: 'Con acceso', n: cuenta((f) => f.activo) },
    { clave: 'agencias', texto: 'Agencias', n: cuenta((f) => f.activo && f.tipo === 'AGENCIA') },
    { clave: 'internos', texto: 'DP World', n: cuenta((f) => f.activo && f.tipo === 'INTERNO') },
    { clave: 'sin_cuenta', texto: 'Sin cuenta', n: cuenta((f) => f.activo && f.cuenta === 'SIN_CUENTA') },
    { clave: 'desactivados', texto: 'Desactivados', n: cuenta((f) => !f.activo) },
  ];

  return (
    <div className="panel-accesos">
      <FormularioAutorizar
        key={prefijado}
        emailInicial={prefijado}
        alGuardar={async (mensaje) => {
          setAviso(mensaje);
          setError(null);
          setPrefijado('');
          await cargar();
        }}
        alFallar={setError}
      />

      {error && (
        <div className="aviso aviso-error" role="alert">
          {error}
        </div>
      )}
      {aviso && <div className="aviso aviso-ok">{aviso}</div>}
      {datos && !datos.cuentasDisponibles && (
        <div className="aviso aviso-info">
          {datos.errorCuentas ?? 'No se pudo leer el estado de las cuentas.'} La lista sigue funcionando; solo falta
          la columna «Cuenta».
        </div>
      )}

      <div className="tarjeta">
        <h3>Lista de acceso</h3>
        <p className="texto-ayuda">
          Solo entran los correos de esta lista, y se comprueba en cada petición: desactivar uno cierra su sesión al
          instante. El personal de DP World que registró anticipos, los ejecutivos activos y quien tiene un rol se
          añaden solos (origen automático); un automático desactivado no vuelve.
        </p>

        <div className="barra-filtros">
          <div className="segmentado" role="tablist">
            {filtros.map((f) => (
              <button
                key={f.clave}
                type="button"
                role="tab"
                aria-selected={filtro === f.clave}
                className={`segmento${filtro === f.clave ? ' activo' : ''}`}
                onClick={() => setFiltro(f.clave)}
              >
                {f.texto} <span className="segmento-n">{f.n}</span>
              </button>
            ))}
          </div>
          <input
            type="search"
            className="buscador-accesos"
            placeholder="Buscar correo o agencia"
            value={busqueda}
            onChange={(e) => setBusqueda(e.target.value)}
            aria-label="Buscar correo o agencia"
          />
        </div>

        {!datos && !error && <p className="texto-ayuda">Cargando…</p>}
        {datos && filas.length === 0 && <p className="texto-ayuda">No hay correos en esta vista.</p>}
        {filas.length > 0 && (
          <div className="contenedor-tabla">
            <table className="tabla-historial tabla-accesos">
              <thead>
                <tr>
                  <th>Correo</th>
                  <th>Tipo</th>
                  <th>Cuenta</th>
                  <th>Último enlace</th>
                  <th className="columna-acciones">Acciones</th>
                </tr>
              </thead>
              <tbody>
                {filas.map((f) => {
                  const estado = f.cuenta ? ETIQUETA_CUENTA[f.cuenta] : null;
                  return (
                    <tr key={f.email} className={f.activo ? undefined : 'fila-apagada'}>
                      <td>
                        <strong className="correo-acceso">{f.email}</strong>
                        {f.organizacion && <div>{f.organizacion}</div>}
                        <div className="texto-ayuda">
                          {f.origen === 'AUTOMATICO' ? 'Automático' : `Añadido por ${f.creadoPor}`}
                          {f.nota ? ` · ${f.nota}` : ''}
                        </div>
                        {!f.activo && (
                          <div className="texto-ayuda">
                            Desactivado por {f.cambiadoPor} el {fecha(f.cambiadoEn)}: {f.motivoCambio}
                          </div>
                        )}
                      </td>
                      <td>
                        <span className={`chip ${f.tipo === 'AGENCIA' ? 'chip-agencia' : 'chip-neutro'}`}>
                          {f.tipo === 'AGENCIA' ? 'Agencia' : 'DP World'}
                        </span>
                      </td>
                      <td>
                        {estado ? (
                          <span className={`chip ${estado.clase}`} title={estado.ayuda}>
                            {estado.texto}
                          </span>
                        ) : (
                          '—'
                        )}
                        {f.ultimoAcceso && <div className="texto-ayuda">Entró {fecha(f.ultimoAcceso)}</div>}
                      </td>
                      <td>
                        {f.ultimoEnlace ? (
                          <>
                            {fecha(f.ultimoEnlace)}
                            <div className="texto-ayuda">
                              {RESULTADO_ENLACE[f.ultimoEnlaceResultado ?? ''] ?? f.ultimoEnlaceResultado}
                            </div>
                          </>
                        ) : (
                          '—'
                        )}
                      </td>
                      <td className="columna-acciones">
                        {desactivando === f.email ? (
                          <form
                            className="confirmar-desactivar"
                            onSubmit={(e) => {
                              e.preventDefault();
                              void accion(f.email, 'desactivar', `${f.email} ya no tiene acceso.`, { motivo });
                            }}
                          >
                            <input
                              autoFocus
                              placeholder="Motivo"
                              value={motivo}
                              onChange={(e) => setMotivo(e.target.value)}
                              aria-label={`Motivo para desactivar ${f.email}`}
                            />
                            <div>
                              <button type="button" className="boton boton-texto" onClick={() => setDesactivando(null)}>
                                Cancelar
                              </button>
                              <button
                                type="submit"
                                className="boton boton-texto boton-peligro"
                                disabled={motivo.trim().length < 5 || ocupado != null}
                              >
                                Desactivar
                              </button>
                            </div>
                          </form>
                        ) : f.activo ? (
                          <div className="acciones-acceso">
                            <button
                              type="button"
                              className="boton boton-texto"
                              disabled={ocupado != null}
                              onClick={() =>
                                void accion(f.email, 'enlace', `Enlace enviado a ${f.email}.`)
                              }
                            >
                              {ocupado === f.email + 'enlace' ? 'Enviando…' : 'Enviar enlace'}
                            </button>
                            {(f.cuenta === 'ACTIVA' || f.cuenta === 'SIN_SEGUNDO_FACTOR') && (
                              <button
                                type="button"
                                className="boton boton-texto"
                                disabled={ocupado != null || f.cuenta !== 'ACTIVA'}
                                title="Para quien cambió de teléfono: al entrar se le pedirá configurarlo de nuevo."
                                onClick={() =>
                                  void accion(
                                    f.email,
                                    'segundo-factor',
                                    `Segundo factor de ${f.email} restablecido: lo configurará al volver a entrar.`,
                                  )
                                }
                              >
                                Restablecer 2FA
                              </button>
                            )}
                            <button
                              type="button"
                              className="boton boton-texto boton-peligro"
                              disabled={ocupado != null}
                              onClick={() => {
                                setDesactivando(f.email);
                                setMotivo('');
                              }}
                            >
                              Desactivar
                            </button>
                          </div>
                        ) : (
                          <button
                            type="button"
                            className="boton boton-texto"
                            disabled={ocupado != null}
                            onClick={() => void accion(f.email, 'reactivar', `${f.email} vuelve a tener acceso.`)}
                          >
                            Reactivar
                          </button>
                        )}
                      </td>
                    </tr>
                  );
                })}
              </tbody>
            </table>
          </div>
        )}
      </div>

      {datos && datos.intentos.length > 0 && (
        <div className="tarjeta">
          <h3>Intentos sin autorización</h3>
          <p className="texto-ayuda">
            Correos que pidieron el enlace en los últimos 30 días sin estar en la lista. No recibieron nada: la pantalla
            les dijo lo mismo que a todos. Si deben entrar, autorícelos.
          </p>
          <div className="contenedor-tabla">
            <table className="tabla-historial">
              <thead>
                <tr>
                  <th>Correo</th>
                  <th className="num">Veces</th>
                  <th>Último intento</th>
                  <th className="columna-acciones"></th>
                </tr>
              </thead>
              <tbody>
                {datos.intentos.map((i) => (
                  <tr key={i.email}>
                    <td>
                      <strong className="correo-acceso">{i.email}</strong>
                    </td>
                    <td className="num">{i.veces}</td>
                    <td>{fecha(i.ultimo)}</td>
                    <td className="columna-acciones">
                      <button
                        type="button"
                        className="boton boton-texto"
                        onClick={() => {
                          setPrefijado(i.email);
                          window.scrollTo({ top: 0, behavior: 'smooth' });
                        }}
                      >
                        Autorizar…
                      </button>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </div>
      )}

      {datos && datos.cuentasSinAutorizar.length > 0 && (
        <div className="tarjeta">
          <h3>Cuentas sin autorización</h3>
          <p className="texto-ayuda">
            Tienen cuenta en el proveedor de identidad pero su correo no está en la lista, así que hoy no pueden entrar.
            Suelen ser cuentas de prueba o de personas que ya no están.
          </p>
          <div className="contenedor-tabla">
            <table className="tabla-historial">
              <thead>
                <tr>
                  <th>Correo</th>
                  <th>Cuenta</th>
                  <th>Último acceso</th>
                  <th className="columna-acciones"></th>
                </tr>
              </thead>
              <tbody>
                {datos.cuentasSinAutorizar.map((c) => (
                  <tr key={c.email}>
                    <td>
                      <strong className="correo-acceso">{c.email}</strong>
                    </td>
                    <td>
                      <span className={`chip ${ETIQUETA_CUENTA[c.cuenta].clase}`}>{ETIQUETA_CUENTA[c.cuenta].texto}</span>
                    </td>
                    <td>{fecha(c.ultimoAcceso)}</td>
                    <td className="columna-acciones">
                      <button
                        type="button"
                        className="boton boton-texto"
                        onClick={() => {
                          setPrefijado(c.email);
                          window.scrollTo({ top: 0, behavior: 'smooth' });
                        }}
                      >
                        Autorizar…
                      </button>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </div>
      )}
    </div>
  );
}

function FormularioAutorizar({
  emailInicial,
  alGuardar,
  alFallar,
}: {
  emailInicial: string;
  alGuardar: (mensaje: string) => Promise<void>;
  alFallar: (mensaje: string) => void;
}) {
  const [email, setEmail] = useState(emailInicial);
  const [tipo, setTipo] = useState<'AGENCIA' | 'INTERNO'>('AGENCIA');
  const [organizacion, setOrganizacion] = useState('');
  const [nota, setNota] = useState('');
  const [enviarEnlace, setEnviarEnlace] = useState(true);
  const [guardando, setGuardando] = useState(false);

  const listo = email.includes('@') && (tipo === 'INTERNO' || organizacion.trim().length > 0);

  async function guardar(evento: React.FormEvent) {
    evento.preventDefault();
    setGuardando(true);
    try {
      const r = await api.post<{ enlaceEnviado: boolean }>('/api/v1/admin/accesos', {
        email: email.trim(),
        tipo,
        organizacion: tipo === 'AGENCIA' ? organizacion.trim() : null,
        nota: nota.trim() || null,
        enviarEnlace,
      });
      const correo = email.trim().toLowerCase();
      setEmail('');
      setOrganizacion('');
      setNota('');
      await alGuardar(
        r.enlaceEnviado
          ? `${correo} autorizado. Se le envió el enlace para crear su contraseña.`
          : `${correo} autorizado. Puede pedir el enlace desde la pantalla de acceso.`,
      );
    } catch (e) {
      alFallar(e instanceof ErrorApi ? e.message : 'No se pudo autorizar el correo.');
    } finally {
      setGuardando(false);
    }
  }

  return (
    <form className="tarjeta formulario-aprobador" onSubmit={guardar}>
      <h3>Autorizar un correo</h3>
      <p className="texto-ayuda">
        Para una agencia de aduana, o para alguien de DP World que todavía no aparece en la lista. Con cualquier
        proveedor de correo. Una agencia solo puede registrar y rendir sus anticipos: nunca recibe roles.
      </p>
      <div className="rejilla-campos">
        <div className="campo campo-ancho">
          <label htmlFor="acc-email">Correo</label>
          <input
            id="acc-email"
            type="email"
            required
            value={email}
            onChange={(e) => setEmail(e.target.value)}
            placeholder="tramites@agencia.com"
          />
        </div>
        <div className="campo">
          <label htmlFor="acc-tipo">Tipo</label>
          <select id="acc-tipo" value={tipo} onChange={(e) => setTipo(e.target.value as 'AGENCIA' | 'INTERNO')}>
            <option value="AGENCIA">Agencia de aduana</option>
            <option value="INTERNO">Personal de DP World</option>
          </select>
        </div>
        {tipo === 'AGENCIA' && (
          <div className="campo">
            <label htmlFor="acc-org">Agencia</label>
            <input
              id="acc-org"
              required
              value={organizacion}
              onChange={(e) => setOrganizacion(e.target.value)}
              placeholder="Nombre de la agencia"
            />
          </div>
        )}
        <div className="campo campo-ancho">
          <label htmlFor="acc-nota">Nota (opcional)</label>
          <input id="acc-nota" value={nota} onChange={(e) => setNota(e.target.value)} placeholder="Quién la pidió, para qué área…" />
        </div>
      </div>
      <label className="casilla">
        <input type="checkbox" checked={enviarEnlace} onChange={(e) => setEnviarEnlace(e.target.checked)} />
        Enviarle ahora el enlace para crear su contraseña
      </label>
      <button type="submit" className="boton boton-primario" disabled={!listo || guardando}>
        {guardando ? 'Autorizando…' : 'Autorizar'}
      </button>
    </form>
  );
}
