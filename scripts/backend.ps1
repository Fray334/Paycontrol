<#
.SYNOPSIS
    Arranca el backend cargando el archivo .env de la raiz del proyecto.

.DESCRIPTION
    Spring Boot lee la configuracion de variables de entorno, pero ni Maven ni PowerShell
    cargan un archivo .env por su cuenta: eso solo lo hace Docker Compose. Ejecutar
    `mvnw spring-boot:run` a pelo arranca sin ninguna de ellas y el fallo aparece tarde y
    disfrazado — la contrasena de base de datos cae al valor por defecto y Flyway responde
    "password authentication failed", que parece un problema de Postgres y no lo es.

    Este script rellena ese hueco. Nunca imprime valores: solo nombres de variables.

.EXAMPLE
    .\scripts\backend.ps1
    .\scripts\backend.ps1 -Objetivo test
    .\scripts\backend.ps1 -Argumentos '--server.port=0','--paycontrol.sync.reconciliar-al-arrancar=true'
#>
[CmdletBinding()]
param(
    # Objetivo de Maven. Por defecto levanta la aplicacion.
    [string]$Objetivo = 'spring-boot:run',

    # Argumentos que recibe la aplicacion, no Maven. Utiles para tareas puntuales.
    [string[]]$Argumentos = @()
)

$ErrorActionPreference = 'Stop'

$raiz = Split-Path -Parent $PSScriptRoot
$rutaEnv = Join-Path $raiz '.env'
$rutaBackend = Join-Path $raiz 'backend'

if (-not (Test-Path $rutaEnv)) {
    throw "No existe $rutaEnv. Copie .env.example y complete los valores."
}

$cargadas = New-Object System.Collections.Generic.List[string]

foreach ($linea in Get-Content $rutaEnv -Encoding UTF8) {
    $texto = $linea.Trim()
    if ($texto -eq '' -or $texto.StartsWith('#')) { continue }

    # Solo el PRIMER '=' separa: los tokens y las cadenas en base64 llevan '=' dentro y
    # partir por todos los truncaria el valor en silencio.
    $corte = $texto.IndexOf('=')
    if ($corte -lt 1) { continue }

    $nombre = $texto.Substring(0, $corte).Trim()
    $valor = $texto.Substring($corte + 1).Trim()

    # Comillas envolventes opcionales, como en cualquier .env.
    if ($valor.Length -ge 2 -and
        (($valor.StartsWith('"') -and $valor.EndsWith('"')) -or
         ($valor.StartsWith("'") -and $valor.EndsWith("'")))) {
        $valor = $valor.Substring(1, $valor.Length - 2)
    }

    if ($valor -eq '') { continue }

    Set-Item -Path "Env:$nombre" -Value $valor
    $cargadas.Add($nombre) | Out-Null
}

Write-Host "Cargadas $($cargadas.Count) variables desde .env" -ForegroundColor DarkGray

# Comprobacion temprana de lo imprescindible: es preferible un mensaje claro aqui a una
# traza de 200 lineas de Spring treinta segundos despues.
$obligatorias = @('DB_PASSWORD', 'FIREBASE_PROJECT_ID')
$faltan = $obligatorias | Where-Object { -not (Get-Item "Env:$_" -ErrorAction SilentlyContinue) }
if ($faltan) {
    throw "Faltan variables en .env: $($faltan -join ', ')"
}

# FIREBASE_CREDENTIALS_PATH es relativa a backend/, que es donde se ejecuta Maven.
if ($env:FIREBASE_CREDENTIALS_PATH) {
    $rutaCredenciales = Join-Path $rutaBackend $env:FIREBASE_CREDENTIALS_PATH
    if (-not (Test-Path $rutaCredenciales)) {
        throw "No se encuentra el archivo de credenciales de Firebase: $rutaCredenciales"
    }
}

Push-Location $rutaBackend
try {
    $mvnw = Join-Path $rutaBackend 'mvnw.cmd'
    if ($Argumentos.Count -gt 0) {
        # spring-boot:run espera los argumentos de la aplicacion en una sola propiedad,
        # separados por espacios.
        & $mvnw $Objetivo "-Dspring-boot.run.arguments=$($Argumentos -join ' ')"
    } else {
        & $mvnw $Objetivo
    }
    exit $LASTEXITCODE
} finally {
    Pop-Location
}
