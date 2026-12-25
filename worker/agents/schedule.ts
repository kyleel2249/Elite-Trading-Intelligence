/**
 * The agents run only when someone presses "Run agents now". Setting ETI_AGENT_SCHEDULE=auto hands them back to the Cron Triggers.
 * The triggers themselves stay: TPSL, order matching and the monitors are never manual.
 */
export const agentSchedule = (env: any): "manual" | "auto" => (env?.ETI_AGENT_SCHEDULE === "auto" ? "auto" : "manual");

/** Written every minute by the Cron Trigger, so TPSL health does not depend on whether agents run. */
export const MONITOR_HEARTBEAT = "monitor:heartbeat";
