// Gera o par de chaves dos avisos no aparelho (VAPID) para o .env. Rodar uma vez por instalação.
// Trocar as chaves depois desliga os avisos de todos os aparelhos já ligados.
const { privateKey } = require('crypto').generateKeyPairSync('ec', { namedCurve: 'prime256v1' });
const { x, y, d } = privateKey.export({ format: 'jwk' });
const b = (s) => Buffer.from(s, 'base64url');
console.log('PUSH_VAPID_PUBLIC_KEY=' + Buffer.concat([Buffer.from([4]), b(x), b(y)]).toString('base64url'));
console.log('PUSH_VAPID_PRIVATE_KEY=' + d);
