# Quick-panel command feedback

- Popup visibility does not reset an in-flight command. Auto-hide/manual close may remove the popup, but the pending state is shared with the standalone panel until completion.
- A successful read-back confirms a state and plays a confirmation sound. Sending alone (including rear defrost, which has no read-back) is not confirmation: the tile shows an unknown state and the toast reports unverified delivery. A requested level can still be used to toggle commands with no read-back, but is never displayed as observed.
- Close on confirmed change is opt-in and separate from the inactivity timeout. Only the original popup closes; the standalone widget does not.
- Automatic off timers retain their prior schedule. An unverified timed command does not claim the equipment is off.
- Remaining device acceptance: use a parked test environment, check delayed/rejected/unverified/confirmed results, close/reopen a popup while pending, standalone panel behavior and the respective settings. Local unit tests and APK build are not vehicle proof.
