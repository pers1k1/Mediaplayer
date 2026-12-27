$ErrorActionPreference = 'Stop'
Push-Location (Split-Path -Parent $PSScriptRoot)
try {
    node --test spicetify/bridge.test.cjs
    if ($LASTEXITCODE -ne 0) { throw 'Spicetify bridge tests failed' }
    $version = (ConvertFrom-StringData (Get-Content gradle.properties -Raw)).mod_version
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $targets = '1.21.11','26.1','26.1.1','26.1.2','26.2','26.3','26.4','26.4.1'
    foreach ($mc in $targets) {
        & .\gradlew.bat "-Pmc=$mc" build --console=plain --max-workers=3
        if ($LASTEXITCODE -ne 0) { throw "Gradle failed for $mc" }
        $folder = if ($mc -eq '1.21.11') { 'build/libs' } else { "build/$mc/libs" }
        $file = Get-Item "$folder/glassmediaplayer-$version+mc$mc.jar"
        $zip = [IO.Compression.ZipFile]::OpenRead($file.FullName)
        try {
            $reader = [IO.StreamReader]::new($zip.GetEntry('fabric.mod.json').Open())
            try { $mod = $reader.ReadToEnd() | ConvertFrom-Json } finally { $reader.Dispose() }
            if ($mod.depends.minecraft -ne $mc -or $mod.version -ne "$version+mc$mc" -or
                $mod.environment -ne 'client' -or $mod.entrypoints.client.Count -ne 1 -or
                $zip.GetEntry('com/persiki84/mediaplayer/GlassSmoke.class') -or
                !$zip.GetEntry('spicetify/glass-lyrics-bridge.js') -or
                !$zip.GetEntry('com/persiki84/mediaplayer/mixin/FontAccess.class')) {
                throw "Unexpected JAR contents for $mc"
            }
        } finally { $zip.Dispose() }
        Write-Output "Verified $($file.Name) $((Get-FileHash $file.FullName -Algorithm SHA256).Hash)"
    }
} finally {
    Pop-Location
}
