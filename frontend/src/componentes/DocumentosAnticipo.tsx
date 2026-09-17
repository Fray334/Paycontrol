import { useCallback, useEffect, useState } from 'react';
import { api, ErrorApi } from '../api/cliente';
import type { DocumentoAnticipo } from '../api/tipos';

/**
 * Documentos de un anticipo: los adjuntos que vienen de SharePoint y los que nacen aquí.
 *
 * Los archivos se abren desde memoria, nunca por un enlace directo al sitio. Un enlace
 * delegaría el permiso en SharePoint, cuyo reparto de accesos es distinto del de esta
 * aplicación y no distingue entre quien rindió, el ejecutivo y las áreas del flujo.
 */

const ETIQUETA_TIPO: Record<string, string> = {
  FACTURA: 'Factura',
  ACTA: 'Acta',
  ORDEN_COMPRA: 'Orden de compra',
  SUSTENTO: 'Sustento',
  CONSTANCIA: 'Constancia',
  OTRO: 'Documento',
};

const ETIQUETA_SUBIBLE: Record<string, string> = {
  ACTA: 'Acta',
  ORDEN_COMPRA: 'Orden de compra',
  SUSTENTO: 'Sustento',
  OTRO: 'Otro',
};

/**
 * @param tiposPermitidos qué puede aportar quien mira. Vacío (el valor por defecto) oculta el
 *   formulario: en el historial la factura se adjunta desde el módulo de rendición, y el acta y
 *   la orden de compra solo las pone Costos. El backend aplica la misma regla, así que esto es
 *   una comodidad, no el control.
 */
export function DocumentosAnticipo({
  anticipoId,
  tiposPermitidos = [],
  refresco = 0,
}: {
  anticipoId: number;
  tiposPermitidos?: string[];
  /** Cambiarlo vuelve a pedir la lista: lo usa quien adjunta desde fuera de este componente. */
  refresco?: number;
}) {
  const [documentos, setDocumentos] = useState<DocumentoAnticipo[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [ocupado, setOcupado] = useState<number | null>(null);
  const [subiendo, setSubiendo] = useState(false);

  const cargar = useCallback(async () => {
    try {
      setDocumentos(await api.get<DocumentoAnticipo[]>(`/api/v1/anticipos/${anticipoId}/documentos`));
      setError(null);
    } catch (e) {
      setError(e instanceof ErrorApi ? e.message : 'No se pudieron cargar los documentos.');
      setDocumentos([]);
    }
  }, [anticipoId]);

  useEffect(() => {
    void cargar();
  }, [cargar, refresco]);

  async function eliminar(doc: DocumentoAnticipo) {
    // El acta, la orden de compra y los sustentos solo viven aquí: prometer que se quitan de
    // SharePoint sería mentir, y el aviso perdería valor justo donde importa.
    const aviso =
      doc.origen === 'SHAREPOINT'
        ? `¿Retirar "${doc.nombre}"? También se quitará del item en SharePoint.`
        : `¿Retirar "${doc.nombre}"? Este documento solo existe en PayControl.`;
    if (!window.confirm(aviso)) {
      return;
    }
    setOcupado(doc.id);
    setError(null);
    try {
      await api.borrar(`/api/v1/anticipos/${anticipoId}/documentos/${doc.id}`);
      await cargar();
    } catch (e) {
      setError(e instanceof ErrorApi ? e.message : 'No se pudo eliminar el documento.');
    } finally {
      setOcupado(null);
    }
  }

  async function abrir(doc: DocumentoAnticipo, descargar: boolean) {
    setOcupado(doc.id);
    setError(null);
    try {
      const blob = await api.descargar(
        `/api/v1/anticipos/${anticipoId}/documentos/${doc.id}/contenido?descargar=${descargar}`,
      );
      const url = URL.createObjectURL(blob);
      if (descargar) {
        const enlace = document.createElement('a');
        enlace.href = url;
        enlace.download = doc.nombre;
        enlace.click();
      } else {
        window.open(url, '_blank', 'noopener');
      }
      // Se libera con retraso: revocarla de inmediato deja la pestaña recién abierta en blanco.
      setTimeout(() => URL.revokeObjectURL(url), 60_000);
      if (!doc.enCache) void cargar();
    } catch (e) {
      setError(e instanceof ErrorApi ? e.message : 'No se pudo abrir el documento.');
    } finally {
      setOcupado(null);
    }
  }

  async function subir(archivo: File, tipo: string) {
    setSubiendo(true);
    setError(null);
    try {
      const formulario = new FormData();
      formulario.append('archivo', archivo);
      formulario.append('tipo', tipo);
      await api.subir(`/api/v1/anticipos/${anticipoId}/documentos`, formulario);
      await cargar();
    } catch (e) {
      setError(e instanceof ErrorApi ? e.message : 'No se pudo subir el documento.');
    } finally {
      setSubiendo(false);
    }
  }

  return (
    <section className="documentos">
      <h4>Documentos</h4>

      {error && (
        <div className="aviso aviso-error" role="alert">
          {error}
        </div>
      )}

      {documentos === null && <p className="texto-ayuda">Cargando documentos…</p>}

      {documentos?.length === 0 && (
        <p className="texto-ayuda">Este anticipo todavía no tiene documentos.</p>
      )}

      {documentos && documentos.length > 0 && (
        <ul className="lista-documentos">
          {documentos.map((d) => (
            <li key={d.id}>
              <span className="chip">{ETIQUETA_TIPO[d.tipo] ?? d.tipo}</span>
              <span className="nombre-documento">{d.nombre}</span>
              <span className="texto-ayuda">
                {d.tamano != null ? `${(d.tamano / 1024).toFixed(0)} KB` : ''}
                {d.origen === 'APLICACION' && d.subidoPor ? ` · ${d.subidoPor}` : ''}
              </span>
              <button
                type="button"
                className="boton boton-texto"
                disabled={ocupado === d.id}
                onClick={() => void abrir(d, false)}
              >
                {ocupado === d.id ? 'Abriendo…' : 'Ver'}
              </button>
              <button
                type="button"
                className="boton boton-texto"
                disabled={ocupado === d.id}
                onClick={() => void abrir(d, true)}
              >
                Descargar
              </button>
              {/* El permiso lo calcula el servidor con la misma regla que aplica al borrar.
                  Ofrecer un boton que va a fallar convierte una regla en una sorpresa. */}
              {d.puedeEliminar && (
                <button
                  type="button"
                  className="boton boton-texto boton-peligro"
                  disabled={ocupado === d.id}
                  onClick={() => void eliminar(d)}
                >
                  Eliminar
                </button>
              )}
            </li>
          ))}
        </ul>
      )}

      {tiposPermitidos.length > 0 && (
        <SubirDocumento tipos={tiposPermitidos} subiendo={subiendo} alSubir={subir} />
      )}
    </section>
  );
}

function SubirDocumento({
  tipos,
  subiendo,
  alSubir,
}: {
  tipos: string[];
  subiendo: boolean;
  alSubir: (archivo: File, tipo: string) => Promise<void>;
}) {
  // `tipos` nunca llega vacio: quien lo renderiza ya comprueba que haya alguno.
  const [tipo, setTipo] = useState(tipos[0] ?? 'OTRO');
  const [archivo, setArchivo] = useState<File | null>(null);

  return (
    <div className="subir-documento">
      <select value={tipo} onChange={(e) => setTipo(e.target.value)} aria-label="Tipo de documento">
        {tipos.map((t) => (
          <option key={t} value={t}>
            {ETIQUETA_SUBIBLE[t] ?? t}
          </option>
        ))}
      </select>
      <input
        type="file"
        aria-label="Archivo"
        onChange={(e) => setArchivo(e.target.files?.[0] ?? null)}
      />
      <button
        type="button"
        className="boton boton-secundario"
        disabled={!archivo || subiendo}
        onClick={() => {
          if (archivo) void alSubir(archivo, tipo).then(() => setArchivo(null));
        }}
      >
        {subiendo ? 'Subiendo…' : 'Adjuntar'}
      </button>
    </div>
  );
}
