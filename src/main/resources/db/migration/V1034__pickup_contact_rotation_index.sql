CREATE INDEX pickup_contact_rotation_idx
    ON pickup_orders (split_part(guest_contact_ciphertext, ':', 2), id)
    WHERE guest_contact_ciphertext IS NOT NULL;
