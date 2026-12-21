--
-- The contents of this file are subject to the license and copyright
-- detailed in the LICENSE and NOTICE files at the root of the source
-- tree and available online at
--
-- http://www.dspace.org/license/
--

-- When the token was generated. Rows without the time count as expired.
ALTER TABLE verification_token ADD COLUMN token_created TIMESTAMP;
