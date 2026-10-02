import { useEffect, useId, useRef, useState } from 'react';
import { api, ErrorApi } from '../api/cliente';
import type {
  AreaGeneralCorreo,
  ConfiguracionCorreos,
  DestinatarioRegistro,
  EntradaDirectorio,
} from '../api/tipos';

/**
 * Sistema → Correos de registro (docs/specs/destinatarios-registro.md).
 *
 * A quién más avisar cuando se registra un anticipo. Quien registra, el ejecutivo y la agencia
 * reciben siempre el aviso; aquí se añade el resto, por área general (administrador general) y por
 * área específica (también su administrador), en Para o CC y, si hace falta, solo para una sede.
 */
export function CorreosRegistro() {
  const [datos, setDatos] = useState<ConfiguracionCorreos | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [aviso, setAviso] = useState<string | null>(null);
  const [abierta, setAbierta] = useState<string | null>(null);
  const [ocupado, setOcupado] = useState(false);

  async function cargar() {
    try {
      const d = await api.get<ConfiguracionCorreos>('/api/v1/destinatarios');
      setDatos(d);
      setError(null);
      setAbierta((a) => a ?? d.areas[0]?.clave ?? null);
    } catch (e) {
      setError(e instanceof ErrorApi ? e.message : 'No se pudo cargar la configuración de correos.');
    }
  }

  useEffect(() => {
    void cargar();
  }, []);

  async function ejecutar(accion: () => Promise<string>) {
    setOcupado(true);
    setAviso(null);
    setError(null);
    try {
      setAviso(await accion());
      await cargar();
    } catch (e) {
      setError(e instanceof ErrorApi ? e.message : 'No se pudo completar la operación.');
    } finally {
      setOcupado(false);
    }
  }

  const cambiarModo = (modo: 'ACTIVO' | 'PRUEBA') =>
    ejecutar(async () => {
      await api.post('/api/v1/destinatarios/modo', { modo });
      return modo === 'PRUEBA'
        ? 'Modo prueba: los avisos de registro van solo al buzón que envía.'
        : 'Modo activo: los avisos de registro llegan a sus destinatarios reales.';
    });

  const comprobar = () =>
    ejecutar(async () => {
      const r = await api.post<{ noEncontrados: number }>('/api/v1/destinatarios/comprobar', {});
      return r.noEncontrados === 0
        ? 'Todos los destinatarios están en el directorio.'
        : `${r.noEncontrados} destinatario(s) ya no están en el directorio: aparecen marcados en rojo.`;
    });

  return (
    <div className="correos-registro">
      <div className="cabecera-formulario">
        <div>
          <h2>Correos de registro</h2>
          <p className="texto-ayuda">
            A quién avisar cuando se registra un anticipo. Quien lo registra, el ejecutivo y la agencia lo
            reciben siempre; aquí se añade a quién más, en Para o en CC.
          </p>
        </div>
      </div>

      {error && (
        <div className="aviso aviso-error" role="alert">
          {error}
        </div>
      )}
      {aviso && <div className="aviso aviso-ok">{aviso}</div>}

      {datos && (
        <div className={`tarjeta modo-correos${datos.modo === 'PRUEBA' ? ' en-prueba' : ''}`}>
          <div>
            <h3>{datos.modo === 'PRUEBA' ? 'Modo prueba' : 'Modo activo'}</h3>
            <p className="texto-ayuda">
              {datos.modo === 'PRUEBA' ? (
                <>
                  Cada aviso de registro va <strong>solo a {datos.buzonPrueba ?? 'el buzón que envía'}</strong>, con
                  una franja que dice a quién le habría llegado.
                </>
              ) : (
                <>
                  Los avisos llegan a sus destinatarios reales. El modo prueba los manda solo a{' '}
                  {datos.buzonPrueba ?? 'el buzón que envía'}.
                </>
              )}
            </p>
          </div>
          {datos.puedeCambiarModo && (
            <div className="acciones-modo">
              <div className="segmentado" role="radiogroup" aria-label="Modo de los avisos">
                {(['ACTIVO', 'PRUEBA'] as const).map((m) => (
                  <button
                    key={m}
                    type="button"
                    role="radio"
                    aria-checked={datos.modo === m}
                    className={`segmento${datos.modo === m ? ' activo' : ''}`}
                    disabled={ocupado}
                    onClick={() => datos.modo !== m && void cambiarModo(m)}
                  >
                    {m === 'ACTIVO' ? 'Activo' : 'Prueba'}
                  </button>
                ))}
              </div>
              <button type="button" className="boton boton-texto" disabled={ocupado} onClick={() => void comprobar()}>
                Comprobar en el directorio
              </button>
            </div>
          )}
        </div>
      )}

      {!datos && !error && <p className="texto-ayuda">Cargando…</p>}

      {datos?.areas.map((g) => (
        <AreaGeneralTarjeta
          key={g.clave}
          area={g}
          sedes={datos.sedes}
          abierta={abierta === g.clave}
          alAbrir={() => setAbierta(abierta === g.clave ? null : g.clave)}
          ocupado={ocupado}
          ejecutar={ejecutar}
        />
      ))}
    </div>
  );
}

function AreaGeneralTarjeta({
  area,
  sedes,
  abierta,
  alAbrir,
  ocupado,
  ejecutar,
}: {
  area: AreaGeneralCorreo;
  sedes: string[];
  abierta: boolean;
  alAbrir: () => void;
  ocupado: boolean;
  ejecutar: (accion: () => Promise<string>) => Promise<void>;
}) {
  const [sedeEjemplo, setSedeEjemplo] = useState(sedes[0] ?? 'CLL');
  const [areaEjemplo, setAreaEjemplo] = useState<number | ''>('');
  const total = area.destinatarios.length + area.areas.reduce((n, a) => n + a.destinatarios.length, 0);

  const ejemplo = () =>
    ejecutar(async () => {
      const r = await api.post<{ enviadoA: string }>('/api/v1/destinatarios/ejemplo', {
        areaGeneral: area.clave,
        areaId: areaEjemplo === '' ? null : areaEjemplo,
        sede: sedeEjemplo,
      });
      return `Ejemplo enviado a ${r.enviadoA}. La franja amarilla dice a quién le llegaría de verdad.`;
    });

  return (
    <section className="tarjeta area-correos">
      <button type="button" className="cabecera-area-correos" aria-expanded={abierta} onClick={alAbrir}>
        <span className="flecha" aria-hidden="true">
          {abierta ? '▾' : '▸'}
        </span>
        <h3>{area.etiqueta}</h3>
        <span className="texto-ayuda">{total === 1 ? '1 destinatario' : `${total} destinatarios`}</span>
      </button>

      {abierta && (
        <div className="cuerpo-area-correos">
          <BloqueDestinatarios
            titulo="Para toda el área"
            ayuda={
              area.editable
                ? 'Reciben el aviso de cualquier anticipo de esta área.'
                : 'Reciben el aviso de cualquier anticipo de esta área. Solo la cambia un administrador general.'
            }
            destinatarios={area.destinatarios}
            editable={area.editable}
            sedes={sedes}
            ocupado={ocupado}
            ejecutar={ejecutar}
            nuevo={{ areaGeneral: area.clave, areaId: null }}
          />

          {area.areas.map((a) => (
            <BloqueDestinatarios
              key={a.id}
              titulo={`Además, solo el área «${a.etiqueta}»`}
              ayuda={`Se suman a los de toda el área cuando el anticipo es de ${a.etiqueta}.`}
              destinatarios={a.destinatarios}
              editable={a.editable}
              sedes={sedes}
              ocupado={ocupado}
              ejecutar={ejecutar}
              nuevo={{ areaGeneral: area.clave, areaId: a.id }}
              compacto
            />
          ))}

          <div className="ejemplo-correos">
            <span className="texto-ayuda">Ver cómo saldría:</span>
            {area.areas.length > 0 && (
              <select
                value={areaEjemplo}
                onChange={(e) => setAreaEjemplo(e.target.value === '' ? '' : Number(e.target.value))}
                aria-label="Área específica del ejemplo"
              >
                <option value="">{area.etiqueta}</option>
                {area.areas.map((a) => (
                  <option key={a.id} value={a.id}>
                    {a.etiqueta}
                  </option>
                ))}
              </select>
            )}
            <select value={sedeEjemplo} onChange={(e) => setSedeEjemplo(e.target.value)} aria-label="Sede del ejemplo">
              {sedes.map((s) => (
                <option key={s} value={s}>
                  Sede {s}
                </option>
              ))}
            </select>
            <button type="button" className="boton boton-secundario" disabled={ocupado} onClick={() => void ejemplo()}>
              Enviar ejemplo
            </button>
          </div>
        </div>
      )}
    </section>
  );
}

function BloqueDestinatarios({
  titulo,
  ayuda,
  destinatarios,
  editable,
  sedes,
  ocupado,
  ejecutar,
  nuevo,
  compacto,
}: {
  titulo: string;
  ayuda: string;
  destinatarios: DestinatarioRegistro[];
  editable: boolean;
  sedes: string[];
  ocupado: boolean;
  ejecutar: (accion: () => Promise<string>) => Promise<void>;
  nuevo: { areaGeneral: string; areaId: number | null };
  compacto?: boolean;
}) {
  const [elegido, setElegido] = useState<EntradaDirectorio | null>(null);
  const [campo, setCampo] = useState<'PARA' | 'CC'>('CC');
  const [sede, setSede] = useState('');
  const [anadiendo, setAnadiendo] = useState(false);

  if (compacto && destinatarios.length === 0 && !editable) return null;

  const agregar = () =>
    ejecutar(async () => {
      await api.post('/api/v1/destinatarios', { ...nuevo, campo, sede: sede || null, email: elegido!.correo });
      const quien = elegido!.nombre ?? elegido!.correo;
      setElegido(null);
      setAnadiendo(false);
      return `${quien} añadido en ${campo === 'PARA' ? 'Para' : 'CC'}.`;
    });

  const quitar = (d: DestinatarioRegistro) =>
    ejecutar(async () => {
      await api.post(`/api/v1/destinatarios/${d.id}/quitar`, {});
      return `${d.nombre ?? d.email} ya no recibe el aviso aquí.`;
    });

  return (
    <div className={`bloque-destinatarios${compacto ? ' compacto' : ''}`}>
      <div className="titulo-bloque">
        <h4>{titulo}</h4>
        <span className="texto-ayuda">{ayuda}</span>
      </div>

      {destinatarios.length === 0 ? (
        <p className="texto-ayuda sin-destinatarios">Nadie más.</p>
      ) : (
        <ul className="lista-destinatarios">
          {destinatarios.map((d) => (
            <li key={d.id} className={d.enDirectorio === false ? 'no-encontrado' : undefined}>
              <span className={`chip ${d.campo === 'PARA' ? 'chip-proceso' : 'chip-neutro'}`}>
                {d.campo === 'PARA' ? 'Para' : 'CC'}
              </span>
              <span className="quien-destinatario">
                <strong>{d.nombre ?? d.email}</strong>
                <span className="texto-ayuda">
                  {d.nombre ? d.email : ''}
                  {d.tipo === 'LISTA' ? ' · lista de distribución' : ''}
                  {d.enDirectorio === false ? ' · ya no está en el directorio' : ''}
                </span>
              </span>
              {d.sede && <span className="chip chip-agencia">Solo sede {d.sede}</span>}
              {editable && (
                <button
                  type="button"
                  className="boton boton-texto boton-peligro"
                  disabled={ocupado}
                  onClick={() => void quitar(d)}
                  aria-label={`Quitar ${d.nombre ?? d.email}`}
                >
                  Quitar
                </button>
              )}
            </li>
          ))}
        </ul>
      )}

      {editable &&
        (anadiendo ? (
          <div className="nuevo-destinatario">
            <BuscadorDirectorio elegido={elegido} alElegir={setElegido} />
            <select value={campo} onChange={(e) => setCampo(e.target.value as 'PARA' | 'CC')} aria-label="Para o CC">
              <option value="CC">En CC</option>
              <option value="PARA">En Para</option>
            </select>
            <select value={sede} onChange={(e) => setSede(e.target.value)} aria-label="Sede">
              <option value="">Cualquier sede</option>
              {sedes.map((s) => (
                <option key={s} value={s}>
                  Solo sede {s}
                </option>
              ))}
            </select>
            <button
              type="button"
              className="boton boton-primario"
              disabled={!elegido || ocupado}
              onClick={() => void agregar()}
            >
              Añadir
            </button>
            <button
              type="button"
              className="boton boton-texto"
              onClick={() => {
                setAnadiendo(false);
                setElegido(null);
              }}
            >
              Cancelar
            </button>
          </div>
        ) : (
          <button type="button" className="boton boton-texto" onClick={() => setAnadiendo(true)}>
            + Añadir destinatario
          </button>
        ))}
    </div>
  );
}

/**
 * Busca personas (de cualquier empresa del directorio) y listas de distribución. El directorio
 * tiene casi 200 000 personas: por eso se exigen tres letras y se enseña empresa y cargo, para no
 * elegir a un homónimo de otro país.
 */
function BuscadorDirectorio({
  elegido,
  alElegir,
}: {
  elegido: EntradaDirectorio | null;
  alElegir: (e: EntradaDirectorio | null) => void;
}) {
  const [texto, setTexto] = useState('');
  const [resultados, setResultados] = useState<EntradaDirectorio[]>([]);
  const [buscando, setBuscando] = useState(false);
  const [fallo, setFallo] = useState<string | null>(null);
  const idLista = useId();
  const temporizador = useRef<number | undefined>(undefined);

  useEffect(() => {
    window.clearTimeout(temporizador.current);
    const q = texto.trim();
    if (q.length < 3 || elegido) {
      setResultados([]);
      return;
    }
    const control = new AbortController();
    temporizador.current = window.setTimeout(async () => {
      setBuscando(true);
      try {
        setResultados(
          await api.get<EntradaDirectorio[]>(`/api/v1/destinatarios/directorio?q=${encodeURIComponent(q)}`, control.signal),
        );
        setFallo(null);
      } catch (e) {
        if ((e as Error).name !== 'AbortError') setFallo(e instanceof ErrorApi ? e.message : 'No se pudo buscar.');
      } finally {
        setBuscando(false);
      }
    }, 350);
    return () => control.abort();
  }, [texto, elegido]);

  if (elegido) {
    return (
      <div className="persona-elegida destinatario-elegido">
        <span>
          <strong>{elegido.nombre ?? elegido.correo}</strong>
          <br />
          <span className="buscador-detalle">{detalle(elegido)}</span>
        </span>
        <button
          type="button"
          className="boton boton-texto"
          onClick={() => {
            alElegir(null);
            setTexto('');
          }}
        >
          Cambiar
        </button>
      </div>
    );
  }

  return (
    <div className="buscador buscador-directorio">
      <input
        value={texto}
        onChange={(e) => setTexto(e.target.value)}
        placeholder="Nombre, apellido, correo o lista (mín. 3 letras)"
        aria-label="Buscar persona o lista"
        aria-controls={idLista}
        autoFocus
      />
      {(resultados.length > 0 || buscando || fallo || texto.trim().length >= 3) && (
        <div className="buscador-lista" id={idLista} role="listbox">
          {buscando && <div className="buscador-vacio">Buscando…</div>}
          {fallo && <div className="buscador-vacio">{fallo}</div>}
          {!buscando && !fallo && resultados.length === 0 && (
            <div className="buscador-vacio">Nada con ese nombre en el directorio.</div>
          )}
          {resultados.map((r) => (
            <button
              key={r.correo}
              type="button"
              role="option"
              aria-selected={false}
              className="buscador-opcion"
              onClick={() => alElegir(r)}
            >
              <span>
                {r.nombre ?? r.correo}
                {r.tipo === 'LISTA' && <span className="chip chip-neutro chip-lista">Lista</span>}
              </span>
              <span className="buscador-detalle">{detalle(r)}</span>
            </button>
          ))}
        </div>
      )}
    </div>
  );
}

function detalle(e: EntradaDirectorio): string {
  return [e.correo, e.tipo === 'LISTA' ? 'lista de distribución' : e.empresa, e.departamento, e.cargo]
    .filter(Boolean)
    .join(' · ');
}
