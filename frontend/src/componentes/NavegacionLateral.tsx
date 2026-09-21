import type { Perfil } from '../api/tipos';

/**
 * Navegacion lateral por modulos.
 *
 * El registro de abajo es la unica lista de modulos que existe: la barra, el titulo de la
 * pantalla y el control de acceso salen todos de aqui. Anadir una casilla del flujo documental
 * es anadir una entrada, no tocar cuatro archivos.
 *
 * `visible` decide por perfil. Ocultar lo que alguien no puede usar es preferible a mostrarlo
 * deshabilitado: una bandeja de otra area no le dice nada a un ejecutivo, y el backend vuelve a
 * comprobar el permiso en cada peticion de todos modos.
 */

export type ClaveModulo =
  | 'solicitud'
  | 'historial'
  | 'catalogos'
  | 'costos'
  | 'mesa-partes'
  | 'contabilidad'
  | 'tablero'
  | 'administracion';

export interface Modulo {
  clave: ClaveModulo;
  etiqueta: string;
  descripcion: string;
  icono: string;
  grupo: 'Anticipos' | 'Flujo documental' | 'Sistema';
  visible: (perfil: Perfil | null) => boolean;
}

const SIEMPRE = () => true;
const SOLO_ADMIN = (p: Perfil | null) => p?.esAdmin === true;
const CON_ROL = (rol: string) => (p: Perfil | null) =>
  p?.esAdmin === true || (p?.roles ?? []).includes(rol);

export const MODULOS: Modulo[] = [
  {
    clave: 'solicitud',
    etiqueta: 'Nueva solicitud',
    descripcion: 'Registrar un anticipo',
    icono: '＋',
    grupo: 'Anticipos',
    visible: SIEMPRE,
  },
  {
    clave: 'historial',
    etiqueta: 'Historial y rendición',
    descripcion: 'Consultar anticipos y adjuntar facturas',
    icono: '☰',
    grupo: 'Anticipos',
    visible: SIEMPRE,
  },
  {
    clave: 'catalogos',
    etiqueta: 'Beneficiarios y clientes',
    descripcion: 'Registrar en la lista de cuentas',
    icono: '⊕',
    grupo: 'Anticipos',
    visible: SIEMPRE,
  },
  {
    clave: 'costos',
    etiqueta: 'Costos',
    descripcion: 'Revisar facturas rendidas',
    icono: '◧',
    grupo: 'Flujo documental',
    visible: CON_ROL('ROLE_COSTOS'),
  },
  {
    clave: 'mesa-partes',
    etiqueta: 'Mesa de partes',
    descripcion: 'Verificar y dar el visto bueno',
    icono: '◨',
    grupo: 'Flujo documental',
    visible: CON_ROL('ROLE_MESA_PARTES'),
  },
  {
    clave: 'contabilidad',
    etiqueta: 'Contabilidad',
    descripcion: 'Cerrar la rendición',
    icono: '◩',
    grupo: 'Flujo documental',
    visible: CON_ROL('ROLE_CONTABILIDAD'),
  },
  {
    clave: 'tablero',
    etiqueta: 'Pendientes por rendir',
    descripcion: 'Cuánto y quién debe factura',
    icono: '▤',
    grupo: 'Sistema',
    // Lo ven el rol TABLERO, los administradores generales y los de área: el backend vuelve a
    // comprobarlo y además recorta lo que cada uno puede mirar.
    visible: (p) => p?.esAdmin === true || (p?.roles ?? []).includes('ROLE_TABLERO')
      || (p?.areasAdministradas ?? []).length > 0,
  },
  {
    clave: 'administracion',
    etiqueta: 'Administración',
    descripcion: 'Aprobadores, identidad y sincronización',
    icono: '⚙',
    grupo: 'Sistema',
    visible: SOLO_ADMIN,
  },
];

export function NavegacionLateral({
  perfil,
  activo,
  alElegir,
  abierta,
  alCerrar,
}: {
  perfil: Perfil | null;
  activo: ClaveModulo;
  alElegir: (clave: ClaveModulo) => void;
  abierta: boolean;
  alCerrar: () => void;
}) {
  const disponibles = MODULOS.filter((m) => m.visible(perfil));
  const grupos = [...new Set(disponibles.map((m) => m.grupo))];

  return (
    <nav className={`navegacion${abierta ? ' abierta' : ''}`} aria-label="Módulos">
      {grupos.map((grupo) => (
        <div key={grupo} className="grupo-navegacion">
          <p className="titulo-grupo">{grupo}</p>
          <ul>
            {disponibles
              .filter((m) => m.grupo === grupo)
              .map((m) => (
                <li key={m.clave}>
                  <button
                    type="button"
                    className={`enlace-modulo${activo === m.clave ? ' activo' : ''}`}
                    aria-current={activo === m.clave ? 'page' : undefined}
                    title={m.descripcion}
                    onClick={() => {
                      alElegir(m.clave);
                      alCerrar();
                    }}
                  >
                    <span className="icono-modulo" aria-hidden="true">
                      {m.icono}
                    </span>
                    <span>
                      <strong>{m.etiqueta}</strong>
                      <em>{m.descripcion}</em>
                    </span>
                  </button>
                </li>
              ))}
          </ul>
        </div>
      ))}
    </nav>
  );
}
