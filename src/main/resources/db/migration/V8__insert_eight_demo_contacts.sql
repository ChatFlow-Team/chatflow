-- Eight additional demo accounts. Password for every demo account: ChatFlow123!
-- The PBKDF2 hash below is the existing Sara demo account hash for that password.
INSERT INTO chatflow.utilisateur
    (numero_telephone, mot_de_passe, pseudo, nom_affiche, statut)
VALUES
    ('+212600000005', 'pbkdf2$120000$Y2hhdGZsb3ctZGVtby1zYXJhLTIwMjY$fkK2ahy6yiEdCSW8aKkcC3tZ9Fs5VKWdsS353OSX9n8', 'lina_demo', 'Lina Demo', 'HORS_LIGNE'),
    ('+212600000006', 'pbkdf2$120000$Y2hhdGZsb3ctZGVtby1zYXJhLTIwMjY$fkK2ahy6yiEdCSW8aKkcC3tZ9Fs5VKWdsS353OSX9n8', 'adam_demo', 'Adam Demo', 'HORS_LIGNE'),
    ('+212600000007', 'pbkdf2$120000$Y2hhdGZsb3ctZGVtby1zYXJhLTIwMjY$fkK2ahy6yiEdCSW8aKkcC3tZ9Fs5VKWdsS353OSX9n8', 'nour_demo', 'Nour Demo', 'HORS_LIGNE'),
    ('+212600000008', 'pbkdf2$120000$Y2hhdGZsb3ctZGVtby1zYXJhLTIwMjY$fkK2ahy6yiEdCSW8aKkcC3tZ9Fs5VKWdsS353OSX9n8', 'younes_demo', 'Younes Demo', 'HORS_LIGNE'),
    ('+212600000009', 'pbkdf2$120000$Y2hhdGZsb3ctZGVtby1zYXJhLTIwMjY$fkK2ahy6yiEdCSW8aKkcC3tZ9Fs5VKWdsS353OSX9n8', 'salma_demo', 'Salma Demo', 'HORS_LIGNE'),
    ('+212600000010', 'pbkdf2$120000$Y2hhdGZsb3ctZGVtby1zYXJhLTIwMjY$fkK2ahy6yiEdCSW8aKkcC3tZ9Fs5VKWdsS353OSX9n8', 'amine_demo', 'Amine Demo', 'HORS_LIGNE'),
    ('+212600000011', 'pbkdf2$120000$Y2hhdGZsb3ctZGVtby1zYXJhLTIwMjY$fkK2ahy6yiEdCSW8aKkcC3tZ9Fs5VKWdsS353OSX9n8', 'aya_demo', 'Aya Demo', 'HORS_LIGNE'),
    ('+212600000012', 'pbkdf2$120000$Y2hhdGZsb3ctZGVtby1zYXJhLTIwMjY$fkK2ahy6yiEdCSW8aKkcC3tZ9Fs5VKWdsS353OSX9n8', 'mehdi_demo', 'Mehdi Demo', 'HORS_LIGNE')
ON CONFLICT DO NOTHING;

-- Make the 12 demo users mutual contacts so every test account can select them
-- directly when creating a group. Existing real users are not modified.
INSERT INTO chatflow.friendship (user_low, user_high)
SELECT LEAST(a.id_utilisateur, b.id_utilisateur), GREATEST(a.id_utilisateur, b.id_utilisateur)
FROM chatflow.utilisateur a
JOIN chatflow.utilisateur b ON a.id_utilisateur < b.id_utilisateur
WHERE a.pseudo IN ('sara_demo','yassine_demo','amina_demo','omar_demo',
                   'lina_demo','adam_demo','nour_demo','younes_demo',
                   'salma_demo','amine_demo','aya_demo','mehdi_demo')
  AND b.pseudo IN ('sara_demo','yassine_demo','amina_demo','omar_demo',
                   'lina_demo','adam_demo','nour_demo','younes_demo',
                   'salma_demo','amine_demo','aya_demo','mehdi_demo')
ON CONFLICT DO NOTHING;
