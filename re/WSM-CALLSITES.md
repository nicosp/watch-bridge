# libwsm2.so: call sites and run-time trap proofs

Which code can reach each exported function of Samsung's `libwsm2.so`, and a repeatable
run-time proof that a chosen set of functions is never called. Written for questions such as
"does `is_WSM_connected` affect the library's results?" (it doesn't: below), so that the next
one takes minutes.

Library: arm64 `libwsm2.so`, SHA-256 `1d4516ff414e9d078098668d52123c544974d7fc57349a83648d2c64adc27cd8` (the audited build, `WSM_AUDITED` in
`env.sh`). Bridges: Samsung's `libwsm2_jni.so` (audited) and ours (`app/wsm-jni/wsm_jni.c`).

## Tools

| tool | what it does |
|---|---|
| `re/wsm_callsites.py <libwsm2.so> --bridge <libwsm2_jni.so>…` | Static map: for each of the 752 exported functions, every site that could reach it (kinds below). Writes `private/wsm-callsites/callsites.{json,md}`: they hold Samsung's symbol names and addresses, so they stay out of the repository. Takes under a second. |
| `re/wsm_trap.py <in.so> <out.so> <functions…\|@unreferenced>` | A copy of the library with `brk #N` as the first instruction of each chosen function, plus a manifest (`<out>.traps.json`). Checks that nothing else in the file changed. |
| `WSM_TRAP="…"` (env.sh `wsm_libs`) | Applies `wsm_trap.py` to the copy of the audited library that a test packages, after the audited-hash check. `app/build-app.sh` refuses to build with it set. |
| `re/wsm-trap-test.sh [functions…\|@unreferenced]` | The proof: a control run, then the WSM crypto test and the simulated watch with both bridges, with the traps in place. Any trap that fires is named with its caller. Default: the three daemon functions. |

Site kinds found by `wsm_callsites.py`: `bl/b` (direct branch to the entry, including
conditional ones), `adr` and `adrp+add` (the entry's address computed in code, i.e. a function
pointer), `got` (a dynamic relocation naming the symbol, and code loading that slot), `plt` (a
call into a PLT stub for it), `data` (the entry's address stored in a data section or as a
relocation addend), `bridge` (imported by a JNI bridge). A function with none of these can only
be reached through an address computed some other way, which is what the traps catch.

## How the library calls itself

- **Through the PLT.** It calls its own exported functions through PLT stubs (2,844 calls), as
  a shared library built with default visibility does. Only 1 call branches to an exported
  entry directly. So a check for direct `bl` to a function's address misses almost everything:
  check relocations naming the symbol (`got`) and calls into its PLT stub (`plt`).
- **Data inside `.text`.** Capstone stops decoding at the first bytes that aren't an
  instruction (at `0x709f8` here, 14 KB before the end of `.text`). The tools set
  `skipdata`; without it a scan silently misses the end of the code.
- **What the bridges import.** Samsung's bridge imports 28 functions; ours imports 19, all
  among Samsung's. The 9 only Samsung's imports are `WSM_Reauth_Server_*` (2),
  `WSM_decryptAndCheckNonce`, `WSM_decryptAndWrap`, `WSM_delegatedWrap`,
  `WSM_encryptWithNonce`, `WSM_generateNonce`, `WSM_getWSMConfirmKey` and `WSM_getWSMEncKey`:
  Samsung's Java declares them, our app never calls them.
- **Inside the library.** Of the bridge-imported functions, only `WSM_getESAPKey` is also
  called inside the library (1 `got`, 1 `plt` site). The others are reached only from a bridge.

## The daemon functions (`is_WSM_connected`, `WSM_connect_to_daemon`, `WSM_disconnect_daemon`)

- **Code.** `is_WSM_connected` returns 0 and the other two return -20 (`#-0x14`), with nothing
  else but the stack-protector check: no state is read or written.
- **Static sites.** None inside the library of any kind. No `dl*` imports and no names in
  `.rodata`, so no lookup by name either. `is_WSM_connected` is imported by both bridges, for
  `CommonNative.isDaemonReachable()` (`Common.is_daemon_reachable()`); nothing in Samsung
  Accessory Service or in our app calls that.
- **Run time.** Trapped, they never fired (proof below). The first run did fire
  `is_WSM_connected`, from `Java_com_sec_android_WSM_CommonNative_isDaemonReachable` in
  Samsung's bridge: the WSM test's own log line asked. That line is gone; the trap showed the
  only caller is the bridge.
- **Conclusion.** They can't affect the library's results: nothing inside the library calls
  them, and they're constant if anything did.

## Where the white-box AES is used: wrapping the session key, not the handshake

- **Static.** `encBlock` and `decBlock` are reached only from the `cbc_wb_*` and `ecb_wb_*`
  wrappers (5 PLT sites each). The only wrappers anything calls are
  `cbc_wb_encrypt_nopadding` (from unexported code at `0x1f9d8`) and
  `cbc_wb_decrypt_nopadding` (from `0x1fb94`).
- **Run time** (`wsm-test` with traps on these functions, 2026-11-24):
  - The whole handshake ran with all four trapped: commitment, both challenges and
    responses, mutual authentication, matching confirmation codes.
  - White-box encryption first fires in `WSM_getESAPKey` (client and server), through
    `0x19a70` → `0x1992c` → `0x1f9d8`.
  - White-box decryption fires only in `createAppKey` (JNI), through `0x1b4f8` → `0x1fb94`.
- **Meaning.** The white-box wraps the session key the library hands out (`getESAPKey`), and
  unwraps it when that key comes back (`createAppKey`). The wrapped key stays on the device
  (the app stores it and passes it back), so this is a local key-hiding layer. The handshake
  and its secrets don't depend on it, and a reimplementation wouldn't need it. That also
  answers FINDINGS §8's "master secret in the white-box tables": whatever the tables hold,
  the handshake doesn't use them.
- **What the WSM code calls instead.** Through the PLT, from the WSM code (`0xe2ac`–`0x22fe0`),
  it calls 50 functions. Elliptic curves: `EC_KEY_new_by_curve_name`, `EC_KEY_generate_key`,
  `ECDH_compute_key`, `EC_POINT_point2oct`/`oct2point`. Hashing: `SHA256*`, `SHA512`,
  one-shot `HMAC`. Encryption: AES-GCM through `EVP_*` (128- and 256-bit keys),
  `EVP_aes_256_ctr`, `AES_cbc_encrypt`. Other: `RAND_bytes`, `BN_dec2bn`, `BN_div`,
  `BN_bin2bn`/`bn2bin`. These are what a trace of the protocol has to log.

## `set_test_suite_identity`: an unused test hook

- **Setter** (export, `0x73a10`, 72 bytes): stores its two 32-bit arguments in two globals in
  `.data` (`0x1b68c4`, `0x1b68c8`; built-in values `0xffffffff` and `0xfffffffe`). Nothing else
  but the stack-protector check.
- **Getter** (unexported, `0x73a58`, right after it): copies the two globals out through two
  pointers (nothing if either is null).
- **Use.** The only accesses to the globals anywhere in `.text` are those two writes and two
  reads. Nothing references the getter: no branch, `adr`/`adrp+add`, stored pointer or
  relocation. Nothing calls the setter either: no static site, and it never fired as a trap
  (`@unreferenced`).
- **What it's for.** Its name suggests a hook for Samsung's own tests to inject identities. In
  this build it has no effect on keys or results.
- **Not the log fingerprints.** The `c.identity.%08x` / `s.identity.%08x` lines in the `WSM` log
  are other code (around `0x17730`). It computes a 32-bit checksum of the client's and the
  server's identity (a helper at `0x1ec68` with zlib `crc32(0, data, len)`'s argument pattern)
  and logs each through the logger callback at info level. It doesn't touch these globals.

## Trap proofs

Each run starts with a **control**: `WSM_Client_init` (called by every handshake) trapped. The
WSM test must crash there, with the function named, or the run stops: a run where traps can't
fire proves nothing. On the x86_64 emulator with ARM translation a trap arrives as `SIGILL`
(berberis `UndefinedInsnThunk`). The guest backtrace's frame `#00` is
`libwsm2.so (<function>+0)`. When Java called the function through JNI, the guest stack ends
at `libnative_bridge_vdso.so`, the translation trampoline.

What the tests run with the traps in place (the proof covers these paths):

- **`wsm-test`**: client and server roles in two processes, protocol version 2: init,
  commitment, both challenges and responses, confirmation codes, app keys, `encrypt2` and
  `decrypt2` both ways.
- **`sim-test`**: the real phone connection against the simulated watch, every model mode.
  That covers full authentication and re-authentication with a stored key on both sides,
  ESAP keys, and secure-channel traffic both ways. It runs once with Samsung's bridge and once
  with ours.

Not covered: code paths none of these tests take (for example protocol version 1 and error
paths). A function only those paths call would not show up.

| date | traps | control | WSM test | sim, Samsung's bridge | sim, our bridge | result |
|---|---|---|---|---|---|---|
| 2026-11-24 | the 3 daemon functions | fired, named | pass, none fired | pass, none fired | pass, none fired | **never called** |
| 2026-11-24 | `@unreferenced`: 418 (427 with our bridge, which imports 9 fewer) | fired, named | pass, none fired | pass, none fired | pass, none fired | **never called** |

Device: Android 17 x86_64 emulator with ARM translation
(`sdk_gphone64_x86_64 CE2A.260420.051.A2`).

To repeat or extend (about 10 minutes):

```
re/wsm-trap-test.sh                     # the daemon functions
re/wsm-trap-test.sh @unreferenced       # every export with no static site
re/wsm-trap-test.sh WSM_encrypt WSM_decrypt
```

Then add a row to the table above.

## Exported functions with no static call site (trapped by `@unreferenced`)

418 functions. Reaching any of them would need an address computed by arithmetic. With all of
them trapped, the tests above ran clean, so none is used on those paths. They include the
exported white-box AES entry points (`cbc_wb_*`, `ecb_wb_*`, `set_test_suite_identity`): these
exports aren't used. Whether the handshake uses white-box code through internal, unexported
functions is a separate question this doesn't settle.

- **WSM interface** (6): `WSM_connect_to_daemon`, `WSM_decrypt`, `WSM_decrypt_V3`, `WSM_disconnect_daemon`, `WSM_encrypt`, `WSM_encrypt_V3`
- **White-box AES entry points** (5): `cbc_wb_decrypt`, `cbc_wb_encrypt`, `ecb_wb_decrypt`, `ecb_wb_encrypt`, `set_test_suite_identity`
- **AES_** (7): `AES_cfb128_encrypt`, `AES_ctr128_encrypt`, `AES_ecb_encrypt`, `AES_ofb128_encrypt`, `AES_unwrap_key`, `AES_wrap_key`, `aes_ctr_set_key`
- **BN_ (BoringSSL)** (61): `BN_BLINDING_invert`, `BN_GENCB_call`, `BN_GENCB_set`, `BN_MONT_CTX_copy`, `BN_MONT_CTX_new`, `BN_MONT_CTX_new_for_modulus`, `BN_abs_is_word`, `BN_asc2bn`, `BN_bn2cbb_padded`, `BN_bn2dec`, `BN_bn2hex`, `BN_bn2le_padded`, `BN_bn2mpi`, `BN_clear`, `BN_clear_free`, `BN_cmp_word`, `BN_copy`, `BN_exp`, `BN_generate_prime_ex`, `BN_get_u64`, `BN_get_word`, `BN_init`, `BN_is_bit_set`, `BN_is_odd`, `BN_is_one`, `BN_is_pow2`, `BN_is_prime_ex`, `BN_is_word`, `BN_less_than_consttime`, `BN_mask_bits`, `BN_mod_add`, `BN_mod_add_quick`, `BN_mod_exp`, `BN_mod_exp2_mont`, `BN_mod_exp_mont_word`, `BN_mod_lshift`, `BN_mod_lshift1`, `BN_mod_lshift1_quick`, `BN_mod_sqr`, `BN_mod_sub`, `BN_mod_sub_quick`, `BN_mod_word`, `BN_mpi2bn`, `BN_nnmod`, `BN_nnmod_pow2`, `BN_num_bits_word`, `BN_num_bytes`, `BN_one`, `BN_primality_test`, `BN_print`, `BN_print_fp`, `BN_pseudo_rand`, `BN_pseudo_rand_range`, `BN_rand_range`, `BN_set_bit`, `BN_set_negative`, `BN_set_u64`, `BN_set_word`, `BN_sqrt`, `BN_to_montgomery`, `BN_value_one`
- **BORINGSSL_** (1): `BORINGSSL_self_test`
- **BUF_** (9): `BUF_MEM_append`, `BUF_MEM_free`, `BUF_MEM_grow`, `BUF_MEM_grow_clean`, `BUF_MEM_new`, `BUF_strdup`, `BUF_strlcat`, `BUF_strlcpy`, `BUF_strnlen`
- **CBB_** (18): `CBB_add_asn1_bool`, `CBB_add_asn1_octet_string`, `CBB_add_asn1_oid_from_text`, `CBB_add_asn1_uint64`, `CBB_add_u16`, `CBB_add_u16_length_prefixed`, `CBB_add_u24`, `CBB_add_u24_length_prefixed`, `CBB_add_u32`, `CBB_add_u8_length_prefixed`, `CBB_data`, `CBB_did_write`, `CBB_discard_child`, `CBB_flush_asn1_set_of`, `CBB_init_fixed`, `CBB_len`, `CBB_reserve`, `CBB_zero`
- **CBS_** (26): `CBS_asn1_bitstring_has_bit`, `CBS_asn1_oid_to_text`, `CBS_contains_zero_byte`, `CBS_copy_bytes`, `CBS_get_any_asn1`, `CBS_get_any_ber_asn1_element`, `CBS_get_asn1`, `CBS_get_asn1_bool`, `CBS_get_asn1_element`, `CBS_get_bytes`, `CBS_get_last_u8`, `CBS_get_optional_asn1_bool`, `CBS_get_optional_asn1_octet_string`, `CBS_get_optional_asn1_uint64`, `CBS_get_u16`, `CBS_get_u16_length_prefixed`, `CBS_get_u24`, `CBS_get_u24_length_prefixed`, `CBS_get_u32`, `CBS_get_u8_length_prefixed`, `CBS_is_valid_asn1_bitstring`, `CBS_mem_equal`, `CBS_peek_asn1_tag`, `CBS_skip`, `CBS_stow`, `CBS_strdup`
- **CRYPTO_** (9): `CRYPTO_POLYVAL_finish`, `CRYPTO_POLYVAL_init`, `CRYPTO_POLYVAL_update_blocks`, `CRYPTO_cfb128_1_encrypt`, `CRYPTO_cfb128_8_encrypt`, `CRYPTO_cleanup_all_ex_data`, `CRYPTO_gcm128_init`, `CRYPTO_gcm128_tag`, `CRYPTO_tls1_prf`
- **CTR*** (3): `CTR_DRBG_clear`, `CTR_DRBG_init`, `CTR_DRBG_reseed`
- **DES_** (4): `DES_ecb_encrypt`, `DES_ede2_cbc_encrypt`, `DES_set_key_unchecked`, `DES_set_odd_parity`
- **ECDSA_** (2): `ECDSA_SIG_get0`, `ECDSA_SIG_set0`
- **EC_ (BoringSSL)** (41): `EC_GFp_mont_method`, `EC_GFp_nistp224_method`, `EC_GFp_nistp256_method`, `EC_GROUP_dup`, `EC_GROUP_get0_generator`, `EC_GROUP_get0_order`, `EC_GROUP_get_cofactor`, `EC_GROUP_get_curve_GFp`, `EC_GROUP_get_curve_name`, `EC_GROUP_get_order`, `EC_GROUP_method_of`, `EC_GROUP_new_curve_GFp`, `EC_GROUP_set_asn1_flag`, `EC_GROUP_set_generator`, `EC_GROUP_set_point_conversion_form`, `EC_KEY_dup`, `EC_KEY_generate_key_fips`, `EC_KEY_get_conv_form`, `EC_KEY_get_enc_flags`, `EC_KEY_get_ex_data`, `EC_KEY_get_ex_new_index`, `EC_KEY_is_opaque`, `EC_KEY_new`, `EC_KEY_set_asn1_flag`, `EC_KEY_set_conv_form`, `EC_KEY_set_enc_flags`, `EC_KEY_set_ex_data`, `EC_KEY_set_group`, `EC_KEY_up_ref`, `EC_METHOD_get_field_type`, `EC_POINT_clear_free`, `EC_POINT_cmp`, `EC_POINT_copy`, `EC_POINT_dbl`, `EC_POINT_invert`, `EC_POINT_is_at_infinity`, `EC_POINT_is_on_curve`, `EC_POINT_make_affine`, `EC_POINT_set_to_infinity`, `EC_POINTs_make_affine`, `EC_get_builtin_curves`
- **ENGINE_** (4): `ENGINE_free`, `ENGINE_new`, `ENGINE_set_ECDSA_method`, `ENGINE_set_RSA_method`
- **ERR_** (28): `ERR_SAVE_STATE_free`, `ERR_add_error_data`, `ERR_add_error_dataf`, `ERR_clear_system_error`, `ERR_error_string`, `ERR_free_strings`, `ERR_func_error_string`, `ERR_get_error`, `ERR_get_error_line`, `ERR_get_error_line_data`, `ERR_get_next_error_library`, `ERR_lib_error_string`, `ERR_load_BIO_strings`, `ERR_load_ERR_strings`, `ERR_load_crypto_strings`, `ERR_peek_error`, `ERR_peek_error_line`, `ERR_peek_error_line_data`, `ERR_peek_last_error_line`, `ERR_peek_last_error_line_data`, `ERR_pop_to_mark`, `ERR_print_errors_fp`, `ERR_reason_error_string`, `ERR_remove_state`, `ERR_remove_thread_state`, `ERR_restore_state`, `ERR_save_state`, `ERR_set_mark`
- **EVP_ (BoringSSL)** (94): `EVP_AEAD_CTX_aead`, `EVP_AEAD_CTX_cleanup`, `EVP_AEAD_CTX_free`, `EVP_AEAD_CTX_get_iv`, `EVP_AEAD_CTX_init`, `EVP_AEAD_CTX_init_with_direction`, `EVP_AEAD_CTX_new`, `EVP_AEAD_CTX_open_gather`, `EVP_AEAD_CTX_seal_scatter`, `EVP_AEAD_CTX_tag_len`, `EVP_AEAD_CTX_zero`, `EVP_AEAD_key_length`, `EVP_AEAD_max_overhead`, `EVP_AEAD_max_tag_len`, `EVP_AEAD_nonce_length`, `EVP_CIPHER_CTX_block_size`, `EVP_CIPHER_CTX_cipher`, `EVP_CIPHER_CTX_cleanup`, `EVP_CIPHER_CTX_copy`, `EVP_CIPHER_CTX_flags`, `EVP_CIPHER_CTX_get_app_data`, `EVP_CIPHER_CTX_init`, `EVP_CIPHER_CTX_iv_length`, `EVP_CIPHER_CTX_key_length`, `EVP_CIPHER_CTX_mode`, `EVP_CIPHER_CTX_nid`, `EVP_CIPHER_CTX_reset`, `EVP_CIPHER_CTX_set_app_data`, `EVP_CIPHER_CTX_set_flags`, `EVP_CIPHER_CTX_set_key_length`, `EVP_CIPHER_CTX_set_padding`, `EVP_CIPHER_block_size`, `EVP_CIPHER_flags`, `EVP_CIPHER_iv_length`, `EVP_CIPHER_key_length`, `EVP_CIPHER_mode`, `EVP_CIPHER_nid`, `EVP_Cipher`, `EVP_CipherFinal_ex`, `EVP_CipherInit`, `EVP_CipherUpdate`, `EVP_DecryptInit`, `EVP_DigestFinal`, `EVP_DigestFinal_ex`, `EVP_DigestInit`, `EVP_DigestInit_ex`, `EVP_DigestUpdate`, `EVP_EncryptInit`, `EVP_MD_CTX_block_size`, `EVP_MD_CTX_cleanup`, `EVP_MD_CTX_copy`, `EVP_MD_CTX_create`, `EVP_MD_CTX_destroy`, `EVP_MD_CTX_free`, `EVP_MD_CTX_init`, `EVP_MD_CTX_md`, `EVP_MD_CTX_new`, `EVP_MD_CTX_reset`, `EVP_MD_CTX_size`, `EVP_MD_CTX_type`, `EVP_MD_block_size`, `EVP_MD_flags`, `EVP_MD_size`, `EVP_MD_type`, `EVP_add_cipher_alias`, `EVP_add_digest`, `EVP_aead_aes_128_gcm`, `EVP_aead_aes_128_gcm_tls12`, `EVP_aead_aes_256_gcm`, `EVP_aead_aes_256_gcm_tls12`, `EVP_aes_128_cbc`, `EVP_aes_128_ctr`, `EVP_aes_128_ecb`, `EVP_aes_128_ofb`, `EVP_aes_192_cbc`, `EVP_aes_192_ctr`, `EVP_aes_192_ecb`, `EVP_aes_192_gcm`, `EVP_aes_256_cbc`, `EVP_aes_256_ecb`, `EVP_aes_256_ofb`, `EVP_des_cbc`, `EVP_des_ecb`, `EVP_des_ede`, `EVP_des_ede3`, `EVP_des_ede3_cbc`, `EVP_des_ede_cbc`, `EVP_has_aes_hardware`, `EVP_md4`, `EVP_md5`, `EVP_md5_sha1`, `EVP_sha1`, `EVP_sha224`, `EVP_sha384`
- **HMAC*** (9): `HMAC_CTX_copy`, `HMAC_CTX_copy_ex`, `HMAC_CTX_free`, `HMAC_CTX_init`, `HMAC_CTX_new`, `HMAC_CTX_reset`, `HMAC_Init`, `HMAC_Update`, `HMAC_size`
- **MD4*** (3): `MD4`, `MD4_Init`, `MD4_Transform`
- **MD5*** (3): `MD5`, `MD5_Init`, `MD5_Transform`
- **OPENSSL_** (6): `OPENSSL_built_in_curves`, `OPENSSL_hash32`, `OPENSSL_strcasecmp`, `OPENSSL_strncasecmp`, `OPENSSL_strnlen`, `OPENSSL_tolower`
- **RAND_** (3): `RAND_enable_fork_unsafe_buffering`, `RAND_pseudo_bytes`, `RAND_set_urandom_fd`
- **RSA_** (30): `RSA_bits`, `RSA_blinding_on`, `RSA_decrypt`, `RSA_default_method`, `RSA_flags`, `RSA_generate_key_fips`, `RSA_get0_crt_params`, `RSA_get0_factors`, `RSA_get0_key`, `RSA_get_ex_data`, `RSA_get_ex_new_index`, `RSA_is_opaque`, `RSA_new`, `RSA_padding_add_PKCS1_type_1`, `RSA_padding_add_none`, `RSA_private_decrypt`, `RSA_private_encrypt`, `RSA_private_transform`, `RSA_public_decrypt`, `RSA_public_encrypt`, `RSA_set0_crt_params`, `RSA_set0_factors`, `RSA_set0_key`, `RSA_set_ex_data`, `RSA_sign_pss_mgf1`, `RSA_sign_raw`, `RSA_size`, `RSA_up_ref`, `RSA_verify_pss_mgf1`, `rsa_default_size`
- **SHA*** (14): `SHA1`, `SHA1_Init`, `SHA1_Transform`, `SHA224`, `SHA224_Final`, `SHA224_Init`, `SHA224_Update`, `SHA256_Transform`, `SHA384`, `SHA384_Final`, `SHA384_Init`, `SHA384_Update`, `SHA512_Init`, `SHA512_Transform`
- **bn_ (BoringSSL internal)** (13): `bn_cmp_words`, `bn_copy_words`, `bn_fits_in_words`, `bn_in_range_words`, `bn_is_bit_set_words`, `bn_less_than_montgomery_R`, `bn_less_than_words`, `bn_minimal_width`, `bn_mont_n0`, `bn_mul_small`, `bn_resize_words`, `bn_set_words`, `bn_to_montgomery_small`
- **ec_ (BoringSSL internal)** (7): `ec_GFp_nistp_recode_scalar_bits`, `ec_GFp_simple_group_get_degree`, `ec_GFp_simple_is_at_infinity`, `ec_GFp_simple_point_init`, `ec_GFp_simple_point_set_to_infinity`, `ec_bignum_to_scalar`, `ec_random_nonzero_scalar`
- **sk_ (stacks)** (12): `sk_deep_copy`, `sk_delete`, `sk_delete_ptr`, `sk_find`, `sk_is_sorted`, `sk_new`, `sk_pop`, `sk_pop_free`, `sk_set_cmp_func`, `sk_shift`, `sk_sort`, `sk_zero`
