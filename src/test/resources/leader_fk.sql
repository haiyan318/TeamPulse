ALTER TABLE membership ADD CONSTRAINT IF NOT EXISTS uk_team_relation UNIQUE (team_id, id);
ALTER TABLE team ADD CONSTRAINT IF NOT EXISTS fk_team_leader FOREIGN KEY (id, leader_id) REFERENCES membership(team_id, id);
