// Frida hook: dump PLAINTEXT SAP service payloads from Samsung Accessory Service.
//
// The Bluetooth wire is AppCipher-encrypted, so a bridge.log capture only shows
// ciphertext. This hooks the WSM AppCipher JNI *inside* Accessory Service, where
// the data is still plaintext, and logs each encrypt (outgoing) / decrypt
// (incoming) with its app key id (which maps to the service channel). Combined
// with the control messages, this reveals every provider's real message schema.
//
// Usage (see capture.sh): frida -U -n com.samsung.accessory -l dump_appcipher.js
//
// Output lines are prefixed CAP: so capture.sh / parse.py can extract them.

'use strict';

function hex(bytes) {
  return Array.prototype.map.call(new Uint8Array(bytes), function (b) {
    return ('0' + (b & 0xff).toString(16)).slice(-2);
  }).join('');
}

function ascii(bytes) {
  var a = new Uint8Array(bytes), s = '';
  for (var i = 0; i < a.length; i++) s += (a[i] >= 32 && a[i] < 127) ? String.fromCharCode(a[i]) : '.';
  return s;
}

Java.perform(function () {
  try {
    var AC = Java.use('com.sec.android.WSM.AppCipher');
    // encrypt(byte[] buf, int off, int len) -> int (new length). buf[off..off+len] is plaintext BEFORE.
    AC.encrypt.overload('[B', 'int', 'int').implementation = function (buf, off, len) {
      try {
        var plain = Java.array('byte', buf).slice(off, off + len);
        send({ dir: 'OUT', appId: this.appID ? this.appID.value : -1, len: len });
        console.log('CAP OUT appId=' + (this.appID ? this.appID.value : '?') +
                    ' len=' + len + ' ascii="' + ascii(plain) + '" hex=' + hex(plain));
      } catch (e) { console.log('CAP ERR enc ' + e); }
      return this.encrypt(buf, off, len);
    };
    AC.decrypt.overload('[B', 'int', 'int').implementation = function (buf, off, len) {
      var r = this.decrypt(buf, off, len);   // decrypts in place, returns plaintext length
      try {
        var plain = Java.array('byte', buf).slice(off, off + r);
        console.log('CAP IN  appId=' + (this.appID ? this.appID.value : '?') +
                    ' len=' + r + ' ascii="' + ascii(plain) + '" hex=' + hex(plain));
      } catch (e) { console.log('CAP ERR dec ' + e); }
      return r;
    };
    console.log('CAP hooks installed on AppCipher.encrypt/decrypt');
  } catch (e) {
    console.log('CAP FATAL ' + e + ' — is com.samsung.accessory running?');
  }

  // Also surface the authMode + service-connection setup from the framework.
  try {
    var SU = Java.use('com.samsung.accessory.utils.SAFrameworkUtils');
    SU.shouldSkipSecurity.implementation = function (version, authMode) {
      console.log('CAP PEER version=' + version + ' authMode=' + authMode);
      return this.shouldSkipSecurity(version, authMode);
    };
  } catch (e) { /* class/name may differ across builds */ }
});
