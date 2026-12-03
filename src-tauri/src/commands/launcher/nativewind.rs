use super::{PackageManager, log_progress, run_setup_command};
use crate::state::{Result, error};
use serde_json::Value;
use std::path::Path;
use tauri::ipc::Channel;
use tokio::fs;

const TAILWIND_CONFIG: &str = r#"module.exports = {
  content: [
    "./app/**/*.{js,jsx,ts,tsx}",
    "./components/**/*.{js,jsx,ts,tsx}",
    "./src/**/*.{js,jsx,ts,tsx}",
  ],
  presets: [require("nativewind/preset")],
};
"#;

const BABEL_CONFIG: &str = r#"module.exports = function (api) {
  api.cache(true);
  return {
    presets: [
      ["babel-preset-expo", { jsxImportSource: "nativewind" }],
      "nativewind/babel",
    ],
  };
};
"#;

const METRO_CONFIG: &str = r#"const { getDefaultConfig } = require("expo/metro-config");
const { withNativeWind } = require("nativewind/metro");

const config = getDefaultConfig(__dirname);

module.exports = withNativeWind(config, { input: "./global.css" });
"#;

fn package_argument(manifest: &Value, name: &str) -> String {
    manifest["dependencies"][name].as_str().map_or_else(|| name.to_owned(), |version| format!("{name}@{version}"))
}

pub(super) async fn install(project: &Path, manager: PackageManager, progress: Option<&Channel<String>>) -> Result<()> {
    let manifest: Value = serde_json::from_slice(&fs::read(project.join("package.json")).await.map_err(error)?).map_err(error)?;
    let expo_manifest: Value = serde_json::from_slice(
        &fs::read(project.join("node_modules/expo/package.json")).await.map_err(error)?
    ).map_err(error)?;
    let reanimated = package_argument(&manifest, "react-native-reanimated");
    let safe_area = package_argument(&manifest, "react-native-safe-area-context");
    let babel = package_argument(&expo_manifest, "babel-preset-expo");

    log_progress(progress, "Installing NativeWind v4 and Expo-compatible native dependencies…");
    let mut runtime = manager.add(false);
    runtime.args(["nativewind@^4", &reanimated, &safe_area]);
    run_setup_command(runtime, project, "Could not install NativeWind runtime packages.", progress).await?;

    log_progress(progress, "Installing Tailwind CSS and build tools…");
    let mut dev = manager.add(true);
    dev.args(["tailwindcss@^3.4.17", "prettier-plugin-tailwindcss@^0.5.11", &babel]);
    run_setup_command(dev, project, "Could not install Tailwind build tools.", progress).await?;

    log_progress(progress, "Writing NativeWind configuration and updating the Expo Router layout…");
    configure(project).await
}

async fn configure(project: &Path) -> Result<()> {
    let app_layout = project.join("app/_layout.tsx");
    let (layout, import_path) = if app_layout.is_file() {
        (app_layout, "../global.css")
    } else {
        (project.join("src/app/_layout.tsx"), "../../global.css")
    };
    if !layout.is_file() {
        return Err("Could not find the Expo Router root layout in the starter project.".into());
    }
    let source = fs::read_to_string(&layout).await.map_err(error)?;
    for (file, contents) in [
        ("tailwind.config.js", TAILWIND_CONFIG),
        ("babel.config.js", BABEL_CONFIG),
        ("metro.config.js", METRO_CONFIG),
        ("global.css", "@tailwind base;\n@tailwind components;\n@tailwind utilities;\n"),
        ("nativewind-env.d.ts", "/// <reference types=\"nativewind/types\" />\n"),
    ] {
        fs::write(project.join(file), contents).await.map_err(|reason| format!("Could not write {file}. {reason}"))?;
    }

    let quoted = format!("import \"{import_path}\"");
    let single_quoted = format!("import '{import_path}'");
    if !source.lines().any(|line| {
        let line = line.trim().trim_end_matches(';');
        line == quoted || line == single_quoted
    }) {
        let newline = if source.contains("\r\n") { "\r\n" } else { "\n" };
        let updated = format!("{quoted};{newline}{}", source.trim_start_matches('\u{feff}'));
        fs::write(&layout, updated).await.map_err(error)?;
    }
    Ok(())
}
