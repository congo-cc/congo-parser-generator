fn describe(command: &Command) -> usize {
    match command {
        Command::Run {
            configuration_file_path,
        }
        => configuration_file_path.len(),
        Command::Pause {
            reason_for_the_pause,
        } => {
            log(reason_for_the_pause);
            0
        }
        Command::Stop => 0
    }
}
