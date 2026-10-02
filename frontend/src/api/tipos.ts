/**
 * Tipos que devuelve el backend. Reflejan los records de Java.
 *
 * CUIDADO con los campos anulables. El backend serializa con
 * `default-property-inclusion: non_null`, asi que un campo vacio NO llega como `null`: llega
 * ausente, y en JavaScript se lee como `undefined`. Los tipos de abajo dicen `| null` porque
 * es lo que declara Java, pero en tiempo de ejecucion puede ser `undefined`, y TypeScript no
 * lo detecta.
 *
 * Consecuencia practica: comparar con `=== null` da falso justo cuando el campo esta vacio.
 * Use siempre `== null`, `?? valor` o una comprobacion de verdad/falsedad.
 */

/** Busqueda paginada: `total` permite avisar de cuantos resultados quedan fuera. */
export interface ResultadoBusqueda<T> {
  items: T[];
  total: number;
  parcial: boolean;
}

export interface Perfil {
  email: string;
  nombre: string;
  esAdmin: boolean;
  roles: string[];
  /** Claves de área que administra. Dan acceso al tablero sin rol explícito. */
  areasAdministradas: string[];
}

export interface AreaGeneral {
  clave: string;
  etiqueta: string;
  requiereSubarea: boolean;
  /** COMPLETO reproduce Screen3_3 de la Power App; REDUCIDO reproduce Screen3_4. */
  formulario: 'COMPLETO' | 'REDUCIDO';
}

export interface Area {
  id: number;
  areaGeneralClave: string;
  etiqueta: string;
  claveAprobacion: string;
}

export interface Concepto {
  id: number;
  areaGeneralClave: string;
  etiqueta: string;
  iniciales: string | null;
  permiteTextoLibre: boolean;
}

export interface Beneficiario {
  id: number;
  titulo: string;
  ruc: string | null;
  cuentaBancaria: string | null;
  moneda: string | null;
}

export interface Ejecutivo {
  id: number;
  nombre: string;
  email: string | null;
  areaClave: string;
}

export interface PendienteRendicion {
  spId: number;
  codigoAnticipo: string | null;
  razonSocial: string | null;
  moneda: string | null;
  importe: number | null;
  fecha: string | null;
  diasTranscurridos: number;
  tieneJustificacionPendiente: boolean;
  /** Falso cuando lo registró otra persona: el usuario no puede rendirlo ni justificarlo. */
  propio: boolean;
  registradoPor: string | null;
  solicitante: string | null;
}

export interface EstadoElegibilidad {
  bloqueado: boolean;
  pendientes: number;
  maximoPermitido: number;
  detalle: PendienteRendicion[];
  apelacionEnCurso: boolean;
  mensaje: string | null;
}

export interface SolicitudRequest {
  areaGeneral: string;
  area?: string;
  solicitante: string;
  concepto: string;
  conceptoPersonalizado?: string;
  razonSocial: string;
  moneda: string;
  importe: number;
  cuentaCorriente?: string;
  tipoOperacion?: string;
  asumeLogistics: string;
  referenciaBl: string;
  referenciaBk?: string;
  cliente?: string;
  sede: string;
  tipoAnticipo?: 'Pago por anticipo' | 'Anticipo directo';
}

export interface SolicitudRespuesta {
  id: number;
  codigoAnticipo: string | null;
  integral: string | null;
  fecha: string;
  mensaje: string;
  avisoHorario: string;
}

export interface FilaHistorial {
  id: number;
  codigoAnticipo: string | null;
  fecha: string | null;
  solicitante: string | null;
  razonSocial: string | null;
  rucBeneficiario: string | null;
  moneda: string | null;
  importe: number | null;
  referenciaBl: string | null;
  referenciaBk: string | null;
  tipoOperacion: string | null;
  concepto: string | null;
  cliente: string | null;
  estado: string | null;
  statusAprob: string | null;
  facturaSubida: boolean;
  nFactura: string | null;
  integral: string | null;
  observaciones: string | null;
  areaGeneral: string | null;
  area: string | null;
  emailUsuario: string | null;
  adjuntos: number;
  puedeSubirFactura: boolean;
  /**
   * Estado interno del recorrido documental. `estado` es el de SharePoint, que dice
   * «Enviado a costos» durante todo el trayecto; este distingue dónde está de verdad.
   */
  estadoExpediente: EstadoExpediente | null;
  /** CLL o PAI. Vacía en lo registrado antes de existir la columna. */
  sede: string | null;
  /** Dónde está en el camino aprobación → pago → rendición → cierre (vista del servidor). */
  situacion: SituacionAnticipo | null;
  /** Lo decide el servidor: pago por confirmar y el usuario es el titular, su administrador o el general. */
  puedeConfirmarPago: boolean;
  /** Administrador general o del área: puede anular y reasignar. */
  puedeGestionar: boolean;
  /** Segundos que quedan para deshacer su anulación; 0 si no hay ninguna reciente. */
  segundosParaDeshacerAnulacion: number;
  /** «Pago por anticipo» o «Anticipo directo»; vacío en los antiguos. */
  tipoAnticipo: string | null;
  /** Directo, pendiente y con PDF: se puede enviar a Costos a mano. */
  puedeEnviarACostos: boolean;
  /** Rendido parcial: «Saldo de X…» o «Rendido en parte: saldo en Y…». */
  infoParticion?: string | null;
  /** Aprobado y con PDF: al rendir por menos del importe se ofrece partir. */
  puedePartir: boolean;
  /** Saldo abierto de una partición: se puede cerrar sin factura. */
  puedeCerrarSaldo: boolean;
  /** Retirado de la lista de trabajo: vive en el histórico. */
  enHistorico?: boolean;
  /** Hora (ms, reloj del navegador) hasta la que se puede deshacer; la calcula la pantalla al cargar. */
  deshacerAnulacionHasta?: number;
}

export type SituacionAnticipo =
  | 'EN_APROBACION'
  | 'APROBADO'
  | 'RECHAZADO'
  | 'PAGO_POR_CONFIRMAR'
  | 'PENDIENTE_FACTURA'
  | 'EN_VALIDACION'
  | 'CERRADO'
  | 'ANULADO';

export interface PaginaHistorial {
  filas: FilaHistorial[];
  total: number;
  pagina: number;
  tamano: number;
  alcanceGlobal: boolean;
}

/** Persona del directorio de Entra ID. `id` es el GUID del objeto, NO el LookupId. */
export interface UsuarioDirectorio {
  id: string;
  nombre: string | null;
  /** Correo con el que se resuelve el LookupId; cae al UPN si la cuenta no tiene buzón. */
  direccion: string | null;
  correo: string | null;
  upn: string | null;
  puesto: string | null;
  area: string | null;
  habilitado: boolean;
}

export interface ReglaAprobador {
  id: number;
  areaClave: string;
  email: string;
  importeMin: number;
  importeMax: number | null;
  orden: number;
  activo: boolean;
  /** Nulo significa que aún no se ha resuelto en SharePoint, no que sea inválido. */
  lookupId: number | null;
}

/**
 * Puente entre el correo con el que alguien inicia sesión y el que SharePoint guarda en sus
 * columnas de persona. Sin un alias verificado, un ejecutivo no puede rendir lo que se pide a
 * su nombre.
 */
export interface AliasIdentidad {
  emailLogin: string;
  emailClaims: string;
  nombre: string | null;
  /** GRAPH y HISTORICO son hechos comprobados; DERIVADO es una conjetura del patrón de correo. */
  origen: 'GRAPH' | 'HISTORICO' | 'DERIVADO' | 'MANUAL';
  verificado: boolean;
  nota: string | null;
}

export interface RespuestaAlias {
  alias: AliasIdentidad[];
  ejecutivosSinAlias: string[];
}

export interface ResultadoResolucion {
  total: number;
  porGraph: number;
  porHistorico: number;
  sinVerificar: number;
}

export interface AdminGeneral {
  email: string;
  /** Viene de ADMIN_EMAILS: manda igual, pero no se puede revocar desde la aplicación. */
  deArranque: boolean;
  creadoPor: string | null;
  nota: string | null;
}

export interface AdminDeArea {
  id: number;
  email: string;
  areaClave: string;
  activo: boolean;
}

/**
 * Documento de un anticipo. `origen` distingue lo replicado de SharePoint de lo que nace en la
 * aplicación: para lo segundo esta fila es el original, no una copia.
 */
export interface DocumentoAnticipo {
  id: number;
  origen: 'SHAREPOINT' | 'APLICACION';
  tipo: 'FACTURA' | 'ACTA' | 'ORDEN_COMPRA' | 'SUSTENTO' | 'CONSTANCIA' | 'OTRO';
  nombre: string;
  contentType: string | null;
  tamano: number | null;
  /** Falso si aún no se ha traído el contenido de SharePoint; se trae al abrirlo. */
  enCache: boolean;
  subidoPor: string | null;
  nota: string | null;
  creadoEn: string;
  /** Lo decide el servidor: depende de quién lo aportó y de en qué área está el expediente. */
  puedeEliminar: boolean;
}

/** Estados del expediente. Solo tres se reflejan en la columna Estado de SharePoint. */
export type EstadoExpediente =
  | 'EN_COSTOS'
  | 'OBSERVADO_POR_COSTOS'
  | 'EN_MESA_PARTES'
  | 'OBSERVADO_POR_MESA'
  | 'EN_CONTABILIDAD'
  | 'OBSERVADO_POR_CONTABILIDAD'
  | 'CERRADO';

/** Acción de bandeja que todavía se puede rectificar. */
export interface AccionReciente {
  anticipoSpId: number;
  codigoAnticipo: string | null;
  tipo: string;
  estadoAnterior: EstadoExpediente;
  estadoNuevo: EstadoExpediente;
  comentario: string | null;
  segundosRestantes: number;
}

export interface FilaBandeja {
  anticipoSpId: number;
  codigoAnticipo: string | null;
  estado: EstadoExpediente;
  areaGeneral: string | null;
  area: string | null;
  solicitante: string | null;
  razonSocial: string | null;
  moneda: string | null;
  importe: number | null;
  fecha: string | null;
  actualizadoEn: string;
  documentos: number;
  emailUsuario: string | null;
  referenciaBl: string | null;
  referenciaBk: string | null;
  integral: string | null;
  cliente: string | null;
  nFactura: string | null;
  tipoOperacion: string | null;
  sede: string | null;
  /** Último motivo de observación o devolución, para saber de qué va sin abrir el detalle. */
  ultimaObservacion: string | null;
  /** «Anticipo directo»: Costos puede adjuntar o corregir su factura desde la bandeja. */
  tipoAnticipo?: string | null;
}

export interface EventoExpediente {
  id: number;
  tipo:
    | 'ENVIO' | 'OBSERVACION' | 'SUBSANACION' | 'VISTO_BUENO' | 'DEVOLUCION' | 'CIERRE'
    | 'REVERSION' | 'EDICION' | 'RESPUESTA' | 'SINCRONIZACION' | 'ANULACION' | 'REASIGNACION';
  estadoAnterior: string | null;
  estadoNuevo: string;
  actorEmail: string;
  actorRol: string;
  comentario: string | null;
  creadoEn: string;
}

export interface DetalleExpediente {
  estado: string;
  etiqueta: string;
  historial: EventoExpediente[];
}

export interface RolAsignado {
  id: number;
  email: string;
  rol: 'COSTOS' | 'MESA_PARTES' | 'CONTABILIDAD';
  activo: boolean;
}

/** Salud de una credencial de Microsoft. Nunca incluye el token, solo si existe y si falla. */
export interface EstadoCredencial {
  audiencia: 'GRAPH' | 'SHAREPOINT' | 'MAIL';
  actualizadoEn: string | null;
  correcta: boolean;
  tieneToken: boolean;
  ultimoError: string | null;
  ultimoErrorEn: string | null;
  /** El refresh token fue revocado o caducó: hay que volver a autorizar la aplicación. */
  requiereReautorizacion: boolean;
}

export interface EstadoSincronizacion {
  clave: string;
  ultimaEjecucion: string | null;
  /** Suma de todas las pasadas desde el principio, NO cuántos elementos hay ahora. */
  procesadosAcumulado: number;
  /** Lo que hay en el espejo en este momento, ya redactado. */
  contenido: string;
  /** Solo los anticipos usan consulta incremental; las cuentas se releen enteras. */
  usaDelta: boolean;
  tieneDelta: boolean;
  ultimoError: string | null;
}

export interface ResultadoSincronizacion {
  operacion: string;
  procesados: number;
  actualizados: number;
  detalle: string | null;
}

/** Pasada de «Volver a buscar Integral». Los contadores son de la pasada en curso o la última. */
export interface EstadoRebusquedaIntegral {
  enCurso: boolean;
  fase: 'INACTIVA' | 'PREPARANDO' | 'BUSCANDO' | 'TERMINADA' | 'DETENIDA' | 'FALLIDA';
  mensaje: string | null;
  /** Con BL/BK reconocible y sin ningún Integral. */
  sinIntegral: number;
  /** Con varios BL/BK y menos Integrales que documentos. */
  posiblesIncompletos: number;
  total: number;
  revisados: number;
  completados: number;
  sinCoincidencia: number;
  /** Se encontraron Integrales, pero ya estaban todos. */
  yaCompletos: number;
  /** Cambiaron durante la pasada o se borraron: no se tocaron. */
  omitidos: number;
  errores: number;
  iniciadoPor: string | null;
  iniciadoEn: string | null;
  terminadoEn: string | null;
  ultimos: {
    anticipoSpId: number;
    codigoAnticipo: string | null;
    anterior: string | null;
    integral: string;
    detalle: string[];
  }[];
}

export interface DocumentoAnalizado {
  referencia: string;
  /** El documento y, si aplica, su forma sin las cuatro letras de la naviera. */
  variantes: string[];
}

/** Resultado del probador de referencias (solo lectura). */
export interface PruebaIntegral {
  segmentos: { documentos: DocumentoAnalizado[]; respaldo: DocumentoAnalizado | null }[];
  coincidencias: { documento: string; buscado: string; integral: string; hoja: string }[];
  sinCoincidencia: string[];
  integral: string;
  indiceCargadoEn: string | null;
}

export interface AltaCatalogo {
  tipo: 'BENEFICIARIO' | 'CLIENTE';
  valor: string;
  elementoSharePoint: number;
  filaNueva: boolean;
}

/** Migración de anticipos rendidos a Historico_Anticipos. Los nulos llegan ausentes. */
export interface ContadoresMigracion {
  revisados?: number;
  pendientes?: number;
  listos?: number;
  conProblemas?: number;
  yaMigrados?: number;
  versionesTotal?: number;
  versionesMax?: number;
  anticipoVersionesMax?: number;
  adjuntosTotal?: number;
  expedientesAbiertos?: number;
  msPorLectura?: number;
  horasEstimadas?: number;
  /** Lotes que escriben (piloto, copia): conteo por resultado y tiempos medidos. */
  MIGRADO?: number;
  MIGRADO_CON_INCIDENCIAS?: number;
  ERROR?: number;
  OMITIDO?: number;
  YA_MIGRADO?: number;
  versionesCopiadas?: number;
  adjuntosCopiados?: number;
  segundos?: number;
  llamadas?: number;
  msPorLlamada?: number;
  segundosPorAnticipo?: number;
  horasEstimadasTotal?: number;
}

export interface LoteMigracion {
  id: number;
  tipo: 'SIMULACION' | 'PILOTO' | 'COMPLETA' | 'REINTENTO' | 'NOCTURNA' | 'RETIRO';
  iniciadoPor: string;
  estado: 'EN_CURSO' | 'TERMINADO' | 'DETENIDO' | 'FALLIDO';
  inicio: string;
  fin?: string | null;
  contadores?: ContadoresMigracion | null;
  mensaje?: string | null;
}

export interface ProgresoMigracion {
  enCurso: boolean;
  loteId?: number | null;
  tipo?: string | null;
  /** LEYENDO_LISTAS o REVISANDO mientras corre. */
  fase?: string | null;
  total: number;
  procesados: number;
  inicio?: string | null;
}

export interface PreparacionHistoricoEstado {
  columnasFaltantes: string[];
  limiteVersiones: number;
  versionado: boolean;
  lista: boolean;
  error?: string | null;
}

export interface EstadoMigracion {
  progreso: ProgresoMigracion;
  preparacion: PreparacionHistoricoEstado;
  lotes: LoteMigracion[];
}

export interface EventoMigracion {
  origenSpId: number;
  resultado: string;
  detalle?: {
    codigo?: string | null;
    /** ID del elemento en Historico_Anticipos, para buscarlo y revisarlo allí. */
    historicoId?: number;
    versiones?: number;
    versionesCopiadas?: number;
    adjuntos?: number;
    adjuntosCopiados?: number;
    duracionMs?: number;
    problemas?: string[];
    avisos?: string[];
  } | null;
  creadoEn: string;
}

export interface PaginaEventosMigracion {
  items: EventoMigracion[];
  total: number;
  porResultado: Record<string, number>;
}

export interface Discrepancia {
  tipo: 'MONTO' | 'BL' | 'LECTURA' | 'SIN_MONTO';
  mensaje: string;
}

/** Una factura leída por el modelo, tal como se muestra antes de rendir. */
export interface FacturaLeida {
  archivo: string;
  /** Comprimido del que salió el PDF, si vino dentro de uno. */
  contenedor: string | null;
  numero: string | null;
  total: number | null;
  referencia: string | null;
  referenciaCoincide: boolean;
}

export interface AnalisisFactura {
  envioId: number;
  estado: string;
  archivos: number;
  importeAnticipo: number | null;
  totalFacturado: number | null;
  diferencia: number | null;
  montoCoincide: boolean;
  blCoincide: boolean;
  /** 1 = el total es el importe del anticipo; 2 o más = ese múltiplo; 0 = no cuadra. */
  veces: number;
  numerosFactura: string[];
  referencias: string[];
  /** Documentos que el anticipo declara en REFERENCIA y REFERENCIA-BK. */
  referenciasAnticipo: string[];
  facturas: FacturaLeida[];
  avisos: string[];
  discrepancias: Discrepancia[];
  mensaje: string;
  requiereConfirmacion: boolean;
}

/** Un tramo del tablero: cuántos anticipos y cuánto importe, por moneda (no se suman entre sí). */
export interface SerieTablero {
  anticipos: number;
  montos: Record<string, number>;
}

/** Una persona. Pendiente de factura + enviado a costos = pendiente por cerrar. */
export interface FilaTablero {
  persona: string;
  pendienteFactura: SerieTablero;
  enviadoCostos: SerieTablero;
  pagoPorConfirmar: SerieTablero;
  /** Pendientes de factura pasados los días de gracia. */
  vencidos: number;
  diasMasAntiguo: number;
}

export interface TableroPendientes {
  agrupacion: 'EJECUTIVO' | 'REGISTRADOR';
  filas: FilaTablero[];
  personas: number;
  pendienteFactura: SerieTablero;
  enviadoCostos: SerieTablero;
  pagoPorConfirmar: SerieTablero;
  /** Áreas incluidas; vacío significa todas. */
  areas: string[];
  calculadoEn: string;
  diasGracia: number;
}

/** Opciones válidas para corregir un anticipo concreto; dependen de su área. */
export interface OpcionesCorreccion {
  editables: string[];
  bloqueados: string[];
  conceptos: { etiqueta: string; permiteTextoLibre: boolean }[];
  tiposOperacion: string[];
  sedes: string[];
  ffww: boolean;
  pideTipoOperacion: boolean;
}

/** Lo que una persona tiene pendiente, para el aviso al entrar. */
export interface MisAvisos {
  porRendir: number;
  vencidos: number;
  porVencer: number;
  porConfirmar: number;
  diasGracia: number;
}

export interface ResultadoAvisos {
  modo: 'PRUEBA' | 'ACTIVO' | 'APAGADO';
  correos: number;
  destinatarios: number;
  anticipos: number;
  notas: string[];
}

export interface EstadoAvisos {
  modo: 'PRUEBA' | 'ACTIVO' | 'APAGADO';
  actualizadoPor: string | null;
  actualizadoEn: string | null;
  recientes: {
    destinatario: string;
    tipo: string;
    modo: 'PRUEBA' | 'ACTIVO';
    anticipos: number;
    enviadoEn: string;
  }[];
}

/** Qué se puede hacer con un anticipo desde la gestión de administradores. */
export interface OpcionesGestion {
  puedeAnular: boolean;
  motivoNoAnulable: string | null;
  puedeReasignar: boolean;
  solicitanteActual: string | null;
  ejecutivos: string[];
}

export type TipoAnticipo = 'Pago por anticipo' | 'Anticipo directo';

/** Respuesta del alta de un anticipo directo: creado, o solo lo leído si hay que confirmar. */
export interface RespuestaDirecto {
  solicitud: SolicitudRespuesta | null;
  analisis: AnalisisFactura;
  avisos: string[];
}

/** Estado de la cuenta de acceso de un correo; nulo si no se pudo leer. */
export type EstadoCuenta = 'SIN_CUENTA' | 'SIN_CONTRASENA' | 'SIN_SEGUNDO_FACTOR' | 'ACTIVA' | 'DESHABILITADA';

/** Un correo de la lista de acceso (Administración → Accesos). */
export interface FilaAcceso {
  email: string;
  tipo: 'INTERNO' | 'AGENCIA';
  organizacion: string | null;
  origen: 'AUTOMATICO' | 'MANUAL';
  activo: boolean;
  nota: string | null;
  creadoPor: string;
  creadoEn: string;
  cambiadoPor: string | null;
  cambiadoEn: string | null;
  motivoCambio: string | null;
  cuenta: EstadoCuenta | null;
  ultimoAcceso: string | null;
  ultimoEnlace: string | null;
  ultimoEnlaceResultado: 'PENDIENTE' | 'ENVIADO' | 'NO_AUTORIZADO' | 'LIMITE' | 'FALLO' | null;
}

export interface PanelAccesos {
  filas: FilaAcceso[];
  intentos: { email: string; veces: number; ultimo: string }[];
  cuentasSinAutorizar: { email: string; cuenta: EstadoCuenta; ultimoAcceso: string | null }[];
  cuentasDisponibles: boolean;
  errorCuentas: string | null;
}

/** Una partición de un anticipo rendido en parte (Administración → Particiones). */
export interface ParticionAnticipo {
  id: number;
  raizCodigo: string;
  originalSpId: number;
  saldoSpId: number | null;
  importeAntes: number;
  importeRendido: number;
  importeSaldo: number;
  moneda: string | null;
  codigoOriginalAntes: string | null;
  codigoOriginalDespues: string;
  codigoSaldo: string;
  estado: 'INICIADA' | 'SALDO_CREADO' | 'ORIGINAL_AJUSTADO' | 'COMPLETA';
  error: string | null;
  creadoPor: string;
  creadoEn: string;
  estadoSaldo: string | null;
  cierreVia: string | null;
  cierreMotivo: string | null;
  cerradoPor: string | null;
}

/** Saldo de partición aún abierto, para la bandeja de Costos. */
export interface SaldoAbierto {
  spId: number;
  codigo: string | null;
  codigoOriginal: string;
  razonSocial: string | null;
  moneda: string | null;
  importe: number | null;
  solicitante: string | null;
  emailUsuario: string | null;
  desde: string;
}

/** Un destinatario configurado del correo de registro (Sistema → Correos de registro). */
export interface DestinatarioRegistro {
  id: number;
  campo: 'PARA' | 'CC';
  email: string;
  nombre: string | null;
  tipo: 'USUARIO' | 'LISTA';
  /** Nulo: cualquier sede. */
  sede: string | null;
  /** Nulo: sin comprobar; false: ya no está en el directorio. */
  enDirectorio: boolean | null;
}

export interface AreaEspecificaCorreo {
  id: number;
  etiqueta: string;
  editable: boolean;
  destinatarios: DestinatarioRegistro[];
}

export interface AreaGeneralCorreo {
  clave: string;
  etiqueta: string;
  editable: boolean;
  destinatarios: DestinatarioRegistro[];
  areas: AreaEspecificaCorreo[];
}

export interface ConfiguracionCorreos {
  areas: AreaGeneralCorreo[];
  modo: 'ACTIVO' | 'PRUEBA';
  puedeCambiarModo: boolean;
  sedes: string[];
  /** Buzón al que van los correos de prueba; ausente si no se pudo averiguar. */
  buzonPrueba?: string;
}

/** Resultado del buscador del directorio: persona o lista, sin identificadores de Microsoft. */
export interface EntradaDirectorio {
  tipo: 'USUARIO' | 'LISTA';
  nombre: string | null;
  correo: string;
  empresa: string | null;
  departamento: string | null;
  cargo: string | null;
}
