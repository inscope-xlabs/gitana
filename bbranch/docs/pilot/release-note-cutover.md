# Release note: Build Branch storage cut-over (P3.5)

- On first use after the update, Build Branch copies existing task records into its database. Existing files are
  not changed or deleted.
- From this version, task progress and newly collected file records are kept in the database only.
- **Rolling back to an older app version will not show newer tasks or newer progress (MIG-6).** A task can
  appear at an earlier step than it had reached.
- Setup drafts, unprovisioned published contracts, templates, repository history, trusted records and the
  operation journal are still kept in files.
