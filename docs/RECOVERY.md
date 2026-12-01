# Going back to the stock software

The whole-device backup you took before installing holds every byte of the device as it was: the stock firmware,
the factory calibration and your data at that moment.

1. Start the installer and put the device in EDL mode (INSTALL.md, steps 1 and 2).
2. Choose **Restore a backup**, pick your whole-device backup, and type `RESTORE` when asked.
3. The installer checks every file of the backup, compares the device with it, writes only what differs, and checks
   each write. The device then starts exactly as it was when you backed it up.

Keep the backup folder whole: Restore needs every file in it. A backup can only be restored to the device it was
taken from; the installer checks this.
