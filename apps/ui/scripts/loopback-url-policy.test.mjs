import {test} from 'node:test';
import assert from 'node:assert/strict';
import {loopbackURL} from './loopback-url-policy.mjs';
test('rejects loopback destinations in production bundles',()=>{
 for(const url of ['http://localhost:8998/api','https://127.0.0.1/api','//localhost/api','http://[::1]:8080'])assert.equal(loopbackURL.test(url),true,url);
});
test('allows relative production destinations and shared HTTPS hostname validation',()=>{
 for(const source of ['/carabo/api','https://birdport.shop/auth/login-key',"['localhost','127.0.0.1','[::1]'].includes(url.hostname)"])assert.equal(loopbackURL.test(source),false,source);
});
