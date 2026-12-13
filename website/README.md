# NativeCore release portal

Run `npm --prefix website ci` and `npm --prefix website run dev` from the repository root. Run `npm --prefix website run build` to produce `website/dist`.

The page reads verified v3.0.4 metadata from `src/release-fallback.json` and displays the original image at `public/desktop-screenshot.png`. When replacing the screenshot, update its dimensions and description in the hero and check the Running Devices crop. The Metro timing is an interactive demonstration.
