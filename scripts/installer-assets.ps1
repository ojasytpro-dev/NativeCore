# Generate 24-bit Inno wizard bitmaps from the same two trapezoids as icon.svg.
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Drawing
$repo = Split-Path -Parent $PSScriptRoot
$assets = Join-Path $repo 'installer/assets'
New-Item -ItemType Directory -Path $assets -Force | Out-Null
Copy-Item (Join-Path $repo 'ui-swing/resources/branding/nativecore.ico') $assets -Force

function Draw-Prism($Graphics, $X, $Y, $Size, $Color) {
    $saved = $Graphics.Save()
    $brush = [Drawing.SolidBrush]::new([Drawing.ColorTranslator]::FromHtml($Color))
    try {
        $Graphics.TranslateTransform($X, $Y)
        $Graphics.ScaleTransform(($Size / 36.0), ($Size / 36.0))
        $Graphics.FillPolygon($brush, [Drawing.Point[]]@('0,24','12,0','28,0','12,24'))
        $Graphics.FillPolygon($brush, [Drawing.Point[]]@('36,12','24,36','8,36','24,12'))
    } finally {
        $brush.Dispose()
        $Graphics.Restore($saved)
    }
}

function New-WizardBitmap([string]$Name, [int]$Width, [int]$Height) {
    $bitmap = [Drawing.Bitmap]::new($Width,$Height,[Drawing.Imaging.PixelFormat]::Format24bppRgb)
    $g = [Drawing.Graphics]::FromImage($bitmap)
    try {
        $g.SmoothingMode = 'AntiAlias'
        $g.TextRenderingHint = 'AntiAliasGridFit'
        if ($Name -eq 'header') {
            $g.Clear([Drawing.Color]::White)
            Draw-Prism $g 9.5 11 36 '#1B1E26'
        } else {
            $g.Clear([Drawing.ColorTranslator]::FromHtml('#15171D'))
            Draw-Prism $g -42 155 244 '#1E222D'
            Draw-Prism $g 18 26 33 '#F4F4F5'
            $word = [Drawing.Font]::new('Segoe UI',21,[Drawing.FontStyle]::Bold,[Drawing.GraphicsUnit]::Pixel)
            $caption = [Drawing.Font]::new('Segoe UI',11,[Drawing.FontStyle]::Regular,[Drawing.GraphicsUnit]::Pixel)
            $muted = [Drawing.SolidBrush]::new([Drawing.ColorTranslator]::FromHtml('#AAB4D1'))
            try {
                $g.DrawString('NativeCore',$word,[Drawing.Brushes]::White,14,72)
                $g.DrawString('React Native & Expo IDE',$caption,$muted,16,103)
            } finally { $word.Dispose(); $caption.Dispose(); $muted.Dispose() }
        }
        $bitmap.Save((Join-Path $assets "wizard-$Name.bmp"),[Drawing.Imaging.ImageFormat]::Bmp)
    } finally { $g.Dispose(); $bitmap.Dispose() }
}
New-WizardBitmap sidebar 164 314
New-WizardBitmap header 55 58
