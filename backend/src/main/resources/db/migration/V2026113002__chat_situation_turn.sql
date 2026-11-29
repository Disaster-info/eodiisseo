create table chat_situation_turn (
    answer_id uuid primary key references ai_answer(answer_id) on delete cascade,
    conversation_id uuid not null,
    turn_no integer not null check (turn_no > 0),
    situation jsonb not null check (jsonb_typeof(situation) = 'object'),
    unique (conversation_id, turn_no)
);
