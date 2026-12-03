mod commands;
mod state;

use commands::{emulator, fs, launcher, lsp, process, terminal};
use state::SharedState;
use tauri::{Manager, RunEvent};

#[cfg_attr(mobile, tauri::mobile_entry_point)]
pub fn run() {
    tauri::Builder::default()
        .plugin(tauri_plugin_opener::init())
        .plugin(tauri_plugin_shell::init())
        .plugin(tauri_plugin_fs::init())
        .plugin(tauri_plugin_dialog::init())
        .manage(SharedState::default())
        .invoke_handler(tauri::generate_handler![
            fs::pick_project_folder,
            launcher::launcher_environment,
            launcher::launcher_project_pulse,
            launcher::create_expo_project,
            launcher::clone_project_repository,
            fs::list_project_files,
            fs::read_project_file,
            fs::read_project_image,
            fs::write_project_file,
            fs::create_project_entry,
            fs::rename_project_entry,
            fs::delete_project_entry,
            fs::reveal_project_entry,
            lsp::start_ts_lsp,
            lsp::send_lsp_message,
            lsp::stop_ts_lsp,
            lsp::read_lsp_document,
            lsp::request_inline_completion,
            process::start_metro_and_run,
            process::expo_go_url,
            process::fast_refresh_metro,
            process::run_npm_script,
            process::run_mobile_task,
            process::start_logcat,
            process::stop_all_processes,
            terminal::spawn_terminal,
            terminal::write_terminal,
            terminal::resize_terminal,
            terminal::kill_terminal,
            emulator::list_devices,
            emulator::set_android_sdk_path,
            emulator::boot_avd_device,
            emulator::start_device_stream,
            emulator::stop_device_stream,
            emulator::check_scrcpy,
            emulator::start_scrcpy_dock,
            emulator::sync_scrcpy_bounds,
            emulator::stop_scrcpy_dock,
            emulator::log_emulator_diagnostic,
            emulator::send_touch,
            emulator::send_key,
            emulator::rotate_device,
            emulator::take_screenshot
        ])
        .on_window_event(|window, event| {
            if window.label() == "main"
                && matches!(event, tauri::WindowEvent::Moved(_) | tauri::WindowEvent::Resized(_))
            {
                emulator::reposition_scrcpy_on_window_move(window.app_handle());
            }
        })
        .build(tauri::generate_context!())
        .expect("error while building NativeCore")
        .run(|app, event| {
            if matches!(event, RunEvent::Exit) {
                tauri::async_runtime::block_on(async {
                    let state = app.state::<SharedState>();
                    let mut state = state.lock().await;
                    state.exiting = true;
                    state.watcher = None;
                    if let Some(server) = state.ts_lsp.take() { server.stop().await; }
                    process::stop(&mut state).await;
                });
            }
        });
}
