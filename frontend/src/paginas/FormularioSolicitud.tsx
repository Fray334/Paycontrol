import { useEffect, useRef, useState } from 'react';
import { api, ErrorApi } from '../api/cliente';
import { ErrorTurnstile, obtenerTokenTurnstile } from '../api/turnstile';
import type {
  AnalisisFactura,
  RespuestaDirecto,
  TipoAnticipo,
  AreaGeneral,
  Beneficiario,
  Concepto,
  Ejecutivo,
  ResultadoBusqueda,
  SolicitudRequest,
  SolicitudRespuesta,
} from '../api/tipos';
import { BuscadorCatalogo } from '../componentes/BuscadorCatalogo';
import { ListaReferencias, unirReferencias } from '../componentes/ListaReferencias';
import { ResumenAnalisis } from '../componentes/RendirFactura';
import { ZonaArchivos } from '../componentes/ZonaArchivos';

/**
 * Formulario de solicitud de anticipo.
 *
 * Reproduce las reglas de Screen3_3 y Screen3_4 de la Power App, con una diferencia de
 * fondo: aqui la validacion es una ayuda, no un control. El backend vuelve a comprobarlo
 * todo contra los catalogos, porque cualquier cosa que decida el navegador es manipulable.
 *
 * Campos que el servidor deriva y que por eso NO estan en el formulario: fecha, correo del
 * usuario, correo de agencia, RUC del beneficiario, codigo de anticipo, estado y aprobadores.
 */

interface Props {
  areaGeneral: AreaGeneral;
  areaEtiqueta: string;
  claveAprobacion: string;
  alRegistrar: (respuesta: SolicitudRespuesta) => void;
  alCancelar: () => void;
  /** Lleva al módulo de alta; el formulario se conserva mientras tanto. */
  alIrACatalogos?: () => void;
}

const CONCEPTO_LIBRE = 'Otros (Ingresar Manualmente)';

export function FormularioSolicitud({
  areaGeneral,
  areaEtiqueta,
  claveAprobacion,
  alRegistrar,
  alCancelar,
  alIrACatalogos,
}: Props) {
  const esCompleto = areaGeneral.formulario === 'COMPLETO';
  const esFfww = areaGeneral.clave === 'FFWW';

  const [conceptos, setConceptos] = useState<Concepto[]>([]);
  const [ejecutivos, setEjecutivos] = useState<Ejecutivo[]>([]);
  const [lineasBudget, setLineasBudget] = useState<string[]>([]);
  // La lista de sedes la da el backend, que es quien la valida: así no hay dos copias.
  const [sedes, setSedes] = useState<string[]>([]);
  const [sede, setSede] = useState('');
  // Se conserva el objeto elegido, no solo el texto: el RUC y la cuenta salen de aqui.
  const [beneficiarioElegido, setBeneficiarioElegido] = useState<Beneficiario | null>(null);

  const [solicitante, setSolicitante] = useState('');
  const [concepto, setConcepto] = useState('');
  const [conceptoPersonalizado, setConceptoPersonalizado] = useState('');
  const [razonSocial, setRazonSocial] = useState('');
  const [moneda, setMoneda] = useState('US$');
  const [importe, setImporte] = useState('');
  const [cuentaCorriente, setCuentaCorriente] = useState('');
  const [tipoOperacion, setTipoOperacion] = useState('');
  const [asumeLogistics, setAsumeLogistics] = useState('No');
  const [referenciaBl, setReferenciaBl] = useState('');
  const [referenciaBk, setReferenciaBk] = useState('');
  // En el formulario completo cada BL y cada BK va en su casilla; el reducido y la línea de
  // budget de FFWW siguen siendo un único valor.
  const [referenciasBl, setReferenciasBl] = useState<string[]>(['']);
  const [referenciasBk, setReferenciasBk] = useState<string[]>(['']);
  const [cliente, setCliente] = useState('');

  const [error, setError] = useState<string | null>(null);
  const [erroresCampo, setErroresCampo] = useState<Record<string, string>>({});
  const [enviando, setEnviando] = useState(false);
  // Una clave por formulario: los reintentos la repiten, asi que un envio que llego a registrarse
  // aunque se perdiera la respuesta no crea un segundo anticipo. Al registrar, el formulario se
  // desmonta y el siguiente nace con otra.
  const claveIntento = useRef(crypto.randomUUID());

  // Anticipo directo: la factura se sube con la solicitud (docs/specs/anticipo-directo.md).
  // FFWD no tiene esta opción por ahora: siempre es pago por anticipo.
  const [tipoAnticipo, setTipoAnticipo] = useState<TipoAnticipo>('Pago por anticipo');
  const esDirecto = !esFfww && tipoAnticipo === 'Anticipo directo';
  const [facturas, setFacturas] = useState<File[]>([]);
  const [comentarioDirecto, setComentarioDirecto] = useState('');
  // Lo leído en las facturas cuando no cuadra: se enseña y se pide confirmar antes de registrar.
  const [lecturaPendiente, setLecturaPendiente] = useState<AnalisisFactura | null>(null);

  // --- Carga de catalogos ---------------------------------------------------------------

  useEffect(() => {
    const control = new AbortController();
    Promise.all([
      api.get<Concepto[]>(`/api/v1/catalogos/areas/${areaGeneral.clave}/conceptos`, control.signal),
      api.get<Ejecutivo[]>(
        `/api/v1/catalogos/ejecutivos?areaClave=${encodeURIComponent(claveAprobacion)}`,
        control.signal,
      ),
      api.get<ResultadoBusqueda<string>>('/api/v1/catalogos/lineas-budget?limite=100', control.signal),
      api.get<{ sedes?: string[] }>('/api/v1/catalogos/opciones', control.signal),
    ])
      .then(([c, e, l, o]) => {
        setConceptos(c);
        setEjecutivos(e);
        setLineasBudget(l.items);
        setSedes(o.sedes ?? []);
      })
      .catch((e) => {
        if ((e as Error).name !== 'AbortError') {
          setError(e instanceof ErrorApi ? e.message : 'No se pudieron cargar los catálogos.');
        }
      });
    return () => control.abort();
  }, [areaGeneral.clave, claveAprobacion]);

  // --- Autorrelleno ---------------------------------------------------------------------

  const cuentaRegistrada = beneficiarioElegido?.cuentaBancaria ?? null;
  const cuentaBloqueada = Boolean(cuentaRegistrada);

  useEffect(() => {
    // Con cuenta registrada manda el maestro. Sin ella, en el formulario reducido la Power
    // App escribia literalmente "Según Oracle".
    if (cuentaRegistrada) {
      setCuentaCorriente(cuentaRegistrada);
    } else if (!esCompleto) {
      setCuentaCorriente('Según Oracle');
    }
  }, [cuentaRegistrada, esCompleto]);

  // En FFWW el BK es una linea contable fija segun el tipo de operacion.
  useEffect(() => {
    if (!esFfww) return;
    if (tipoOperacion === 'Marítimo') {
      setReferenciaBk('6319.1002.OPE-18.0000.000000.186.0000.482.639902');
    } else if (tipoOperacion === 'Aéreo') {
      setReferenciaBk('6319.1002.OPE-18.0000.000000.186.0000.481.639902');
    }
  }, [esFfww, tipoOperacion]);

  const conceptoElegido = conceptos.find((c) => c.etiqueta === concepto);
  const permiteTextoLibre = conceptoElegido?.permiteTextoLibre ?? concepto === CONCEPTO_LIBRE;
  const esExportacion = tipoOperacion === 'Exportación';
  const blEfectivo = esCompleto ? unirReferencias(referenciasBl) : referenciaBl.trim();
  const bkEfectivo = esCompleto && !esFfww ? unirReferencias(referenciasBk) : referenciaBk.trim();

  // Si cambia lo que se comparó con la factura, la confirmación anterior ya no vale.
  useEffect(() => {
    setLecturaPendiente(null);
  }, [importe, moneda, referenciaBl, referenciaBk, referenciasBl, referenciasBk, facturas, tipoAnticipo]);

  const tiposOperacion = esFfww
    ? ['Marítimo', 'Aéreo']
    : ['Importación', 'Exportación', 'No aplica'];

  // --- Envio ----------------------------------------------------------------------------

  function validarEnCliente(): Record<string, string> {
    const fallos: Record<string, string> = {};
    if (!sede) fallos.sede = 'Seleccione la sede';
    if (!solicitante) fallos.solicitante = 'Seleccione el ejecutivo';
    if (!concepto) fallos.concepto = 'Seleccione el concepto';
    if (permiteTextoLibre && !conceptoPersonalizado.trim()) {
      fallos.conceptoPersonalizado = 'Describa el concepto';
    }
    if (!beneficiarioElegido) {
      fallos.razonSocial = 'Elija un beneficiario de la lista';
    }
    const valor = Number(importe);
    if (!importe || Number.isNaN(valor) || valor <= 0) {
      fallos.importe = 'Indique un importe mayor que cero';
    } else if (Math.round(valor * 100) !== valor * 100) {
      fallos.importe = 'Máximo 2 decimales';
    }
    if (!blEfectivo) fallos.referenciaBl = 'Indique la referencia o BL';
    else if (blEfectivo.length > 255) fallos.referenciaBl = 'Los BL no caben: máximo 255 caracteres en total';
    if (esCompleto && !tipoOperacion) fallos.tipoOperacion = 'Indique el tipo de operación';
    // Regla portada: en exportación el BK es obligatorio porque el Integral se busca por él.
    if (esExportacion && !bkEfectivo) {
      fallos.referenciaBk = 'El BK es obligatorio en operaciones de exportación';
    } else if (bkEfectivo.length > 255) {
      fallos.referenciaBk = 'Los BK no caben: máximo 255 caracteres en total';
    }
    if (!cuentaCorriente.trim()) fallos.cuentaCorriente = 'Indique la cuenta o código de pago';
    if (esDirecto && facturas.length === 0) fallos.facturas = 'Adjunte al menos una factura';
    return fallos;
  }

  async function enviar(evento: React.FormEvent | null, confirmado = false) {
    evento?.preventDefault();
    setError(null);

    const fallos = validarEnCliente();
    setErroresCampo(fallos);
    if (Object.keys(fallos).length > 0) return;

    const peticion: SolicitudRequest = {
      areaGeneral: areaGeneral.clave,
      area: areaEtiqueta,
      solicitante,
      concepto,
      conceptoPersonalizado: permiteTextoLibre ? conceptoPersonalizado.trim() : undefined,
      razonSocial: beneficiarioElegido!.titulo,
      moneda,
      importe: Number(importe),
      cuentaCorriente: cuentaBloqueada ? undefined : cuentaCorriente.trim(),
      tipoOperacion: tipoOperacion || undefined,
      asumeLogistics,
      referenciaBl: blEfectivo,
      referenciaBk: bkEfectivo || undefined,
      cliente: cliente.trim() || undefined,
      sede,
      tipoAnticipo: esFfww ? 'Pago por anticipo' : tipoAnticipo,
    };

    setEnviando(true);
    try {
      // El token se pide aqui y no al montar: solo vale para un envio y caduca en minutos.
      const token = await obtenerTokenTurnstile();
      if (esDirecto) {
        const formulario = new FormData();
        formulario.append('datos', new Blob([JSON.stringify(peticion)], { type: 'application/json' }));
        for (const f of facturas) formulario.append('archivos', f);
        formulario.append('confirmado', String(confirmado));
        if (comentarioDirecto.trim()) formulario.append('comentario', comentarioDirecto.trim());
        const r = await api.subir<RespuestaDirecto>('/api/v1/solicitudes/directo', formulario, token,
          claveIntento.current);
        if (!r.solicitud) {
          setLecturaPendiente(r.analisis);
          return;
        }
        alRegistrar({
          ...r.solicitud,
          mensaje: [r.solicitud.mensaje, ...r.avisos].join(' '),
        });
      } else {
        alRegistrar(await api.post<SolicitudRespuesta>('/api/v1/solicitudes', peticion, token, claveIntento.current));
      }
    } catch (e) {
      if (e instanceof ErrorApi) {
        setError(e.message);
        if (e.campos) setErroresCampo(e.campos);
      } else if (e instanceof ErrorTurnstile) {
        setError(e.message);
      } else {
        setError('No se pudo registrar la solicitud.');
      }
    } finally {
      setEnviando(false);
    }
  }

  const campo = (nombre: string) => erroresCampo[nombre];

  return (
    <form onSubmit={enviar} className="tarjeta formulario-solicitud">
      <header className="cabecera-formulario">
        <div>
          <h2>Solicitud de anticipo</h2>
          <p className="texto-ayuda">
            {areaGeneral.etiqueta}
            {areaEtiqueta && areaEtiqueta !== areaGeneral.etiqueta ? ` · ${areaEtiqueta}` : ''}
          </p>
        </div>
      </header>

      {error && (
        <div className="aviso aviso-error" role="alert">
          {error}
        </div>
      )}

      <div className="rejilla-campos">
        {!esFfww && (
          <Campo
            etiqueta="Tipo de anticipo"
            error={campo('tipoAnticipo')}
            ayuda={
              esDirecto
                ? 'La factura se adjunta ahora; pasa a Costos cuando contabilidad genere el PDF.'
                : 'Se paga primero y la factura se rinde después, en Historial y rendición.'
            }
            requerido
            ancho
          >
            <select value={tipoAnticipo} onChange={(e) => setTipoAnticipo(e.target.value as TipoAnticipo)}>
              <option value="Pago por anticipo">Pago por anticipo</option>
              <option value="Anticipo directo">Anticipo directo</option>
            </select>
          </Campo>
        )}

        <Campo etiqueta="1. Sede" error={campo('sede')} requerido>
          <select value={sede} onChange={(e) => setSede(e.target.value)}>
            <option value="">Seleccione…</option>
            {sedes.map((s) => (
              <option key={s} value={s}>
                {s}
              </option>
            ))}
          </select>
        </Campo>

        <Campo etiqueta="2. Ejecutivo de servicio" error={campo('solicitante')} requerido>
          <select value={solicitante} onChange={(e) => setSolicitante(e.target.value)}>
            <option value="">Seleccione…</option>
            {ejecutivos.map((e) => (
              <option key={e.id} value={e.nombre}>
                {e.nombre}
              </option>
            ))}
          </select>
        </Campo>

        <Campo etiqueta="3. Concepto" error={campo('concepto')} requerido>
          <select value={concepto} onChange={(e) => setConcepto(e.target.value)}>
            <option value="">Seleccione…</option>
            {conceptos.map((c) => (
              <option key={c.id} value={c.etiqueta}>
                {c.etiqueta}
              </option>
            ))}
          </select>
        </Campo>

        {permiteTextoLibre && (
          <Campo
            etiqueta="Describa el concepto"
            error={campo('conceptoPersonalizado')}
            requerido
            ancho
          >
            <input
              value={conceptoPersonalizado}
              onChange={(e) => setConceptoPersonalizado(e.target.value)}
              maxLength={120}
              placeholder="Detalle del pago"
            />
          </Campo>
        )}

        <Campo etiqueta="4. Razón social del beneficiario" error={campo('razonSocial')} requerido ancho>
          <BuscadorCatalogo<Beneficiario>
            ruta="/api/v1/catalogos/beneficiarios"
            valor={razonSocial}
            alCambiar={(texto, elemento) => {
              setRazonSocial(texto);
              setBeneficiarioElegido(elemento);
            }}
            textoDe={(b) => b.titulo}
            detalleDe={(b) =>
              [b.ruc, b.cuentaBancaria ? `Cuenta: ${b.cuentaBancaria}` : null]
                .filter(Boolean)
                .join(' · ') || null
            }
            marcador="Escriba el nombre o el RUC…"
          />
          {alIrACatalogos && (
            <button type="button" className="boton boton-texto enlace-catalogo" onClick={alIrACatalogos}>
              ¿No está en la lista? Registrarlo
            </button>
          )}
        </Campo>

        <Campo etiqueta="5. RUC del beneficiario" ayuda="Lo completa el sistema">
          <input value={beneficiarioElegido?.ruc ?? ''} readOnly disabled />
        </Campo>

        <Campo etiqueta="6. Moneda" requerido>
          <select value={moneda} onChange={(e) => setMoneda(e.target.value)}>
            <option value="US$">US$</option>
            <option value="S/">S/</option>
          </select>
        </Campo>

        <Campo
          etiqueta="7. Importe (incluido IGV)"
          error={campo('importe')}
          ayuda="Use punto para los decimales"
          requerido
        >
          <input
            type="number"
            step="0.01"
            min="0.01"
            value={importe}
            onChange={(e) => setImporte(e.target.value)}
            placeholder="0.00"
          />
        </Campo>

        <Campo
          etiqueta="8. Número de cuenta o código de pago"
          error={campo('cuentaCorriente')}
          ayuda={cuentaBloqueada ? 'Cuenta registrada del beneficiario' : undefined}
          requerido
          ancho
        >
          <input
            value={cuentaCorriente}
            onChange={(e) => setCuentaCorriente(e.target.value)}
            readOnly={cuentaBloqueada}
            disabled={cuentaBloqueada}
          />
        </Campo>

        {esCompleto && (
          <Campo etiqueta="9. Tipo de operación" error={campo('tipoOperacion')} requerido>
            <select value={tipoOperacion} onChange={(e) => setTipoOperacion(e.target.value)}>
              <option value="">Seleccione…</option>
              {tiposOperacion.map((t) => (
                <option key={t} value={t}>
                  {t}
                </option>
              ))}
            </select>
          </Campo>
        )}

        <Campo etiqueta="10. ¿Asume Logistics?" requerido>
          <select value={asumeLogistics} onChange={(e) => setAsumeLogistics(e.target.value)}>
            <option value="No">No</option>
            <option value="Si">Sí</option>
          </select>
        </Campo>

        <Campo
          etiqueta={esCompleto ? '11. BL' : '11. Referencia / tipo de pago'}
          error={campo('referenciaBl')}
          ayuda={esCompleto ? 'Un BL por casilla. Si pega una lista, se reparte sola.' : undefined}
          requerido
          ancho
        >
          {esCompleto ? (
            <ListaReferencias etiqueta="BL" valores={referenciasBl} alCambiar={setReferenciasBl} />
          ) : (
            <input
              value={referenciaBl}
              onChange={(e) => setReferenciaBl(e.target.value)}
              maxLength={255}
            />
          )}
        </Campo>

        {esCompleto ? (
          <Campo
            etiqueta="12. BK"
            error={campo('referenciaBk')}
            ayuda={
              esExportacion
                ? 'Obligatorio: el Integral se busca por el BK en exportaciones'
                : esFfww
                  ? 'Línea contable asignada automáticamente'
                  : undefined
            }
            requerido={esExportacion}
            ancho
          >
            {esFfww ? (
              <input value={referenciaBk} readOnly disabled />
            ) : (
              <ListaReferencias etiqueta="BK" valores={referenciasBk} alCambiar={setReferenciasBk} />
            )}
          </Campo>
        ) : (
          <Campo etiqueta="11. Línea de Budget" ancho>
            <select value={referenciaBk} onChange={(e) => setReferenciaBk(e.target.value)}>
              <option value="">Seleccione…</option>
              {lineasBudget.map((l) => (
                <option key={l} value={l}>
                  {l}
                </option>
              ))}
            </select>
          </Campo>
        )}

        {!esFfww && (
          <Campo etiqueta="13. Cliente" error={campo('cliente')} ancho>
            <BuscadorCatalogo<string>
              ruta="/api/v1/catalogos/clientes"
              valor={cliente}
              alCambiar={(texto) => setCliente(texto)}
              textoDe={(c) => c}
              marcador="Escriba para buscar entre los clientes…"
            />
            {alIrACatalogos && (
              <button type="button" className="boton boton-texto enlace-catalogo" onClick={alIrACatalogos}>
                ¿No está en la lista? Registrarlo
              </button>
            )}
          </Campo>
        )}
      </div>

      {esDirecto && (
        <section className="facturas-directo">
          <h3>Facturas del anticipo directo</h3>
          <ZonaArchivos
            archivos={facturas}
            alCambiar={setFacturas}
            extensiones={['.pdf', '.zip']}
            descripcion="las facturas (PDF o .zip)"
            ayuda="Hasta 10 archivos de 15 MB. Se leen el importe, el número y el BL/BK de cada factura y se comparan con esta solicitud."
            deshabilitado={enviando}
          />
          {campo('facturas') && <p className="mensaje-error">{campo('facturas')}</p>}
          <div className="campo campo-comentario">
            <label htmlFor="comentario-directo">
              Comentario <span className="texto-ayuda">(opcional)</span>
            </label>
            <textarea
              id="comentario-directo"
              rows={2}
              maxLength={1000}
              value={comentarioDirecto}
              disabled={enviando}
              onChange={(e) => setComentarioDirecto(e.target.value)}
              placeholder="Por ejemplo: la factura incluye dos BL del mismo embarque."
            />
          </div>
          {lecturaPendiente && <ResumenAnalisis analisis={lecturaPendiente} moneda={moneda} />}
        </section>
      )}

      <p className="texto-ayuda nota-derivados">
        La fecha, su correo y la cadena de aprobadores los asigna el sistema al registrar.
      </p>

      <div className="acciones">
        {lecturaPendiente ? (
          <button
            type="button"
            className="boton boton-primario"
            disabled={enviando}
            onClick={() => void enviar(null, true)}
          >
            {enviando ? 'Registrando…' : 'Registrar de todos modos'}
          </button>
        ) : (
          <button type="submit" className="boton boton-primario" disabled={enviando}>
            {enviando ? (esDirecto ? 'Leyendo facturas…' : 'Registrando…') : 'Enviar solicitud'}
          </button>
        )}
        <button
          type="button"
          className="boton boton-secundario"
          onClick={alCancelar}
          disabled={enviando}
        >
          Cancelar
        </button>
      </div>
    </form>
  );
}

/** Envoltura de campo con etiqueta, ayuda y mensaje de error. */
function Campo({
  etiqueta,
  error,
  ayuda,
  requerido,
  ancho,
  children,
}: {
  etiqueta: string;
  error?: string;
  ayuda?: string;
  requerido?: boolean;
  ancho?: boolean;
  children: React.ReactNode;
}) {
  return (
    <div className={`campo${ancho ? ' campo-ancho' : ''}${error ? ' campo-con-error' : ''}`}>
      <label>
        {etiqueta}
        {requerido && <span className="obligatorio"> *</span>}
      </label>
      {children}
      {ayuda && !error && <span className="texto-ayuda">{ayuda}</span>}
      {error && <span className="mensaje-error">{error}</span>}
    </div>
  );
}
