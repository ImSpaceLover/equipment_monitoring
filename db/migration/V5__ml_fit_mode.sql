-- =====================================================================
--  Migration V5: threshold mode of the ML twin (docs/plans/ML_FALSE_ALARMS_PLAN.md
--  step 3, docs/DECISIONS.md item 60). fit_mode says how the model's FIT was computed:
--  "spec" = the spec formula mean(|E|) + 4*std(|E|), "calibrated" = the GPD (peaks
--  over threshold) quantile of |E| for the target false-alarm rate. fit_spec keeps the
--  spec-formula threshold even for calibrated models, so the UI can show both.
--  ml_model.fit_threshold keeps meaning "the threshold in use".
-- =====================================================================
SET search_path TO monitoring;

ALTER TABLE ml_model ADD COLUMN fit_mode varchar(20) NOT NULL DEFAULT 'spec';
ALTER TABLE ml_model ADD COLUMN fit_spec numeric;
COMMENT ON COLUMN ml_model.fit_mode IS 'Способ расчёта порога FIT: spec (формула ТЗ) или calibrated (по допустимому числу ложных срабатываний)';
COMMENT ON COLUMN ml_model.fit_spec IS 'Порог по формуле ТЗ mean(|E|)+4*std(|E|), хранится и при калиброванном режиме';