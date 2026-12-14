param(
    [string]$Model = "gemini-omni-flash-preview",
    [string]$Resolution = "360p",
    [int]$Duration = 5
)

$ErrorActionPreference = "Stop"
$RepoRoot = Resolve-Path (Join-Path $PSScriptRoot "..")
Set-Location $RepoRoot

if ([string]::IsNullOrWhiteSpace($env:GEMINI_API_KEY)) {
    $env:GEMINI_API_KEY = [Environment]::GetEnvironmentVariable("GEMINI_API_KEY", "User")
}
if ([string]::IsNullOrWhiteSpace($env:GEMINI_API_KEY)) {
    Write-Error "GEMINI_API_KEY is not set. Set it in your User environment variables first."
    exit 1
}

$genScript = Join-Path $env:USERPROFILE ".gemini\config\plugins\gemini-api\skills\gemini-omni-flash-api\scripts\video\generate_video.py"
$keyframeDir = Join-Path $RepoRoot "assets\mascot-keyframes"
$rawOutDir = Join-Path $RepoRoot "build\mascot-videos-raw"
$androidRawDir = Join-Path $RepoRoot "apps\Aegin\src\androidMain\res\raw"
New-Item -ItemType Directory -Force -Path $rawOutDir, $androidRawDir | Out-Null

$clips = @(
    @{
        Key = "idle"
        Keyframe = Join-Path $keyframeDir "mascot_idle.jpg"
        Prompt = "Seamless 3D character animation loop. The cute silver metallic robot puppy sits calmly in the exact center of the dark midnight-navy studio. Gentle natural breathing chest movement, one soft natural eye blink, subtle curious micro-glance, tiny golden clockwork gears slowly rotating inside the glowing cyan translucent ears, and a very gentle wag of the bronze spring tail. Locked tripod studio camera, zero camera movement, consistent dark studio lighting, silent."
    },
    @{
        Key = "working"
        Keyframe = Join-Path $keyframeDir "mascot_working.jpg"
        Prompt = "Seamless 3D character animation loop. The cute silver metallic robot puppy wearing sleek matte-charcoal headphones with cyan LED rings is focused and typing diligently on the glowing mini laptop in the dark midnight-navy studio. Alternating metallic front paws tapping the glowing cyan keys rhythmically, subtle concentrated head nods, soft cyan screen glow reflecting on its silver face, tiny golden gears spinning quickly inside the cyan ears, and a gentle wag of the bronze spring tail. Locked tripod studio camera, zero camera movement, silent."
    },
    @{
        Key = "listening"
        Keyframe = Join-Path $keyframeDir "mascot_listening.jpg"
        Prompt = "Seamless 3D character animation loop. The cute silver metallic robot puppy listens attentively in the exact center of the dark midnight-navy studio. Gentle curious head tilt, ears perking slightly forward with soft pulsing cyan glow and slowly turning golden clockwork gears inside the ears, natural eye blink, attentive eyes looking at the viewer. Locked tripod studio camera, zero camera movement, silent."
    },
    @{
        Key = "happy"
        Keyframe = Join-Path $keyframeDir "mascot_happy.jpg"
        Prompt = "Seamless 3D character animation loop. The cute silver metallic robot puppy celebrates happily in the exact center of the dark midnight-navy studio. Joyful open smile, playful gentle wave of the raised front paw showing pink paw pads, happy wag of the coiled bronze spring tail, sparkling eyes, and softly glowing cyan ear gears. Locked tripod studio camera, zero camera movement, silent."
    }
)

$ffmpeg = python -c "import imageio_ffmpeg; print(imageio_ffmpeg.get_ffmpeg_exe())"

foreach ($clip in $clips) {
    $rawMp4 = Join-Path $rawOutDir "mascot_$($clip.Key)_raw.mp4"
    $finalMp4 = Join-Path $androidRawDir "mascot_$($clip.Key).mp4"

    Write-Host "`n[1/2] Rendering 3D loop: $($clip.Key) ($Duration s @ $Resolution)..." -ForegroundColor Cyan
    & python $genScript $clip.Prompt `
        --model $Model `
        --first-frame $clip.Keyframe `
        --last-frame $clip.Keyframe `
        --duration $Duration `
        --resolution $Resolution `
        --output $rawMp4
    if ($LASTEXITCODE -ne 0) {
        Write-Error "Failed to generate $($clip.Key) video."
        exit 1
    }

    Write-Host "[2/2] Center-cropping to 360x360 muted mobile MP4 -> $finalMp4" -ForegroundColor Green
    & $ffmpeg -y -i $rawMp4 `
        -vf "crop=ih:ih:(iw-ih)/2:0,scale=360:360:flags=lanczos" `
        -an -c:v libx264 -profile:v baseline -level 3.1 -pix_fmt yuv420p `
        -crf 24 -movflags +faststart $finalMp4
    if ($LASTEXITCODE -ne 0) {
        Write-Error "ffmpeg optimization failed for $($clip.Key)."
        exit 1
    }
}

Write-Host "`nAll 4 mascot 3D video loops ready in $androidRawDir!" -ForegroundColor Green
