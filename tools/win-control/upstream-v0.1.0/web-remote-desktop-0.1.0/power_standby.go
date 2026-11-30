package main

// Sleep on Modern Standby (S0 low power idle, "AoAc") laptops.
//
// Those machines have no S3 state. SetSuspendState on them either fails or,
// on some firmware, drops the machine into hibernate (or a broken S3 path),
// which is not what "Sleep" on the phone means. Windows itself enters Modern
// Standby when the display turns off with no power request held, so that is
// the only thing the helper does there.

// systemPowerCapabilitiesSize is sizeof(SYSTEM_POWER_CAPABILITIES) (winnt.h).
const systemPowerCapabilitiesSize = 76

// Byte offsets in SYSTEM_POWER_CAPABILITIES (one byte per field from
// PowerButtonPresent): SystemS3 is byte 5, AoAc byte 20; BatteryScale starts
// at 32 and the five SYSTEM_POWER_STATE fields end the struct at 76.
const (
	spcSystemS3 = 5
	spcAoAc     = 20
)

type sleepMethod int

const (
	sleepSuspend    sleepMethod = iota // SetSuspendState (S3), display off if Windows refuses
	sleepDisplayOff                    // Modern Standby: display off only, never SetSuspendState
)

// parsePowerCapabilities reads AoAc and SystemS3 from the raw
// SYSTEM_POWER_CAPABILITIES that CallNtPowerInformation(SystemPowerCapabilities) fills.
func parsePowerCapabilities(b []byte) (aoac, s3, ok bool) {
	if len(b) < systemPowerCapabilitiesSize {
		return false, false, false
	}
	return b[spcAoAc] != 0, b[spcSystemS3] != 0, true
}

// chooseSleepMethod: AoAc (S0 low power idle) always means display-off
// standby. When the capabilities cannot be read, the old path stays
// (SetSuspendState, display off when it fails).
func chooseSleepMethod(aoac, s3, known bool) sleepMethod {
	if known && aoac {
		return sleepDisplayOff
	}
	return sleepSuspend
}
