<#
.SYNOPSIS
    Compara el espejo de Postgres con SharePoint y corrige las diferencias.

.DESCRIPTION
    Retira del espejo los anticipos que ya no existen en SharePoint y desactiva a los
    ejecutivos que desaparecieron de la lista de cuentas. Hace falta porque la consulta
    incremental solo informa de una baja si ya habia un punto de partida establecido: lo
    borrado antes de la primera pasada, o mientras el enlace de delta estuvo caducado, no se
    anuncia nunca. Un anticipo que sigue en el espejo sin existir en el origen bloquea a su
    titular por una rendicion que ya no debe.

    NO se puede ejecutar con el backend levantado. Ambos procesos comparten la misma fila de
    'ms_credential', y los refresh tokens de Microsoft rotan: en cuanto uno lo renueva, el otro
    sigue con el anterior, y reutilizarlo hace que Entra ID revoque la familia entera de tokens
    (AADSTS50173). El sintoma llega tarde y disfrazado — la sincronizacion deja de funcionar y
    hay que volver a autorizar la aplicacion a mano.

    Por eso el script comprueba el puerto antes de arrancar. La comprobacion es la parte
    importante; el puerto efimero solo evita el choque de sockets, que era el menor de los dos
    problemas.

.EXAMPLE
    # Con el backend detenido:
    .\scripts\reconciliar.ps1

    # Con el backend en marcha, sin detenerlo: use el boton del panel de administracion
    # (Administracion -> Sincronizacion -> Reconciliar), que corre dentro del mismo proceso.
#>
[CmdletBinding()]
param(
    # Solo para casos en los que se sabe que ningun otro proceso usa las credenciales.
    [switch]$Forzar
)

$ErrorActionPreference = 'Stop'

if (-not $Forzar) {
    $enMarcha = Get-NetTCPConnection -LocalPort 8080 -State Listen -ErrorAction SilentlyContinue
    if ($enMarcha) {
        throw @'
El backend esta levantado en el puerto 8080.

Ejecutar la reconciliacion en paralelo hace que ambos procesos renueven el mismo refresh
token de Microsoft, y Entra ID revoca la familia completa al detectar la reutilizacion
(AADSTS50173). Entonces hay que volver a autorizar la aplicacion a mano.

Opciones:
  1. Detenga el backend y vuelva a ejecutar este script.
  2. O use el boton "Reconciliar" del panel de administracion, que corre dentro del proceso
     que ya esta en marcha y comparte sus credenciales sin duplicarlas.
'@
    }
}

& (Join-Path $PSScriptRoot 'backend.ps1') -Argumentos @(
    '--server.port=0',
    '--paycontrol.sync.reconciliar-al-arrancar=true',
    # La tarea programada no pinta nada en una ejecucion que dura unos segundos.
    '--paycontrol.sync.enabled=false'
)
