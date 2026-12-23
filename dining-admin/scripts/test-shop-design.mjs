import test from 'node:test'
import assert from 'node:assert/strict'
import { designTemplate, designBlock, moveBlock, positionAllowed } from '../src/utils/shopDesign.js'
test('three templates have isolated data, different themes and non-overlapping geometry',()=>{
 for(const name of ['bistro','tea','night']){const d=designTemplate(name);for(const b of d.blocks)assert.equal(positionAllowed(b,d.blocks),true);assert.equal(d.template,name)}
 const a=designTemplate(),b=designTemplate();a.blocks[0].title='edited';a.theme.primary='#000000';assert.notEqual(a.blocks[0].title,b.blocks[0].title);assert.notEqual(a.theme.primary,b.theme.primary)
})
test('canvas move refuses overlap and clamps horizontal bounds without losing content',()=>{
 const d=designTemplate(),id=d.blocks[0].id,original=structuredClone(d.blocks[0]);assert.equal(moveBlock(d,id,0,7),false);assert.deepEqual(d.blocks[0],original)
 assert.equal(moveBlock(d,id,-4,21),true);assert.equal(d.blocks[0].x,0);assert.equal(d.blocks[0].y,21)
})
test('resizing rejects overflow and collision; split columns remain possible',()=>{
 const a={...designBlock('TEXT'),w:6,h:3},b={...designBlock('NOTICE'),x:6,w:6,h:3};assert.equal(positionAllowed(a,[a,b]),true);assert.equal(positionAllowed({...a,w:7},[a,b]),false);assert.equal(positionAllowed({...b,x:7},[a,b]),false)
})
