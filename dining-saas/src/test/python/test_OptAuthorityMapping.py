import copy
import importlib.util
import pathlib
import unittest

ROOT=pathlib.Path(__file__).resolve().parents[4]
spec=importlib.util.spec_from_file_location('order_settle',ROOT/'docs/db/migrations/order-settle-v430.py')
module=importlib.util.module_from_spec(spec);spec.loader.exec_module(module)

class OptAuthorityMappingTest(unittest.TestCase):
    def setUp(self):
        stamp='2026-12-03 10:00:00.000'
        self.snapshot=dict(format='IF-OPT-02/v1',database='isolated_opt_test',selectedRoles=[[1,2],[1,3]],exportedAt=stamp,
            roles=[dict(id=r,merchant_id=1,role_code='arbitrary'+str(r),name='Custom',is_super=0,remark=None,created_at=stamp,updated_at=stamp) for r in [2,3]],
            grants=[dict(id=r+10,merchant_id=1,role_id=r,perm_id=6,created_at=stamp,updated_at=stamp) for r in [2,3]],
            users=[dict(id=7,merchant_id=1,username='cashier',is_super=0,status=1,scope_mode='ALL',token_version=4,authorization_version=5)],
            bindings=[dict(id=r+20,merchant_id=1,user_id=7,role_id=r,created_at=stamp,updated_at=stamp) for r in [2,3]],shops=[],dictionary=copy.deepcopy(module.DICT),auditReferences=[])
        self.snapshot['sha256']=module.digest(self.snapshot)
        self.mapping=dict(snapshotSha256=self.snapshot['sha256'],reviewedBy='isolated fixture owner',grantTimestamp=stamp,roles=[
            dict(merchantId=1,roleId=2,mode='preserve-both',evidence='frozen pre-split capability',settleGrantId=32),
            dict(merchantId=1,roleId=3,mode='settle-only',evidence='explicit fixture policy',settleGrantId=33)])
    def test_exact_mapping_preserves_or_removes_refund_and_bumps_shared_user_once(self):
        sql,states=module.render(self.snapshot,self.mapping)
        self.assertEqual({6,23},{g['perm_id'] for g in states['after']['grants'] if g['role_id']==2})
        self.assertEqual({23},{g['perm_id'] for g in states['after']['grants'] if g['role_id']==3})
        self.assertEqual([7],states['changedUsers']);self.assertEqual(5,states['after']['users'][0]['token_version'])
        self.assertEqual(6,states['after']['users'][0]['authorization_version'])
        self.assertNotIn("role_code='cashier'",sql)
        self.assertLess(sql.index("already-applied"),sql.index('DELETE FROM admin_role_permission'))
        self.assertIn('entire batch refused',sql);self.assertIn('ROLLBACK; RESIGNAL',sql)
    def test_refund_only_invalidates_old_token_even_when_grants_are_unchanged(self):
        for decision in self.mapping['roles']: decision['mode']='refund-only'
        _,states=module.render(self.snapshot,self.mapping)
        self.assertEqual(states['before']['grants'],states['after']['grants'])
        self.assertEqual(5,states['after']['users'][0]['token_version'])
        self.assertEqual([7],states['changedUsers'])
    def test_missing_mapping_or_unreviewed_mode_refused(self):
        self.mapping['roles'].pop()
        with self.assertRaises(ValueError): module.render(self.snapshot,self.mapping)
        self.setUp();self.mapping['roles'][1]['mode']='pending'
        with self.assertRaises(ValueError): module.render(self.snapshot,self.mapping)
    def test_snapshot_or_dictionary_drift_refused(self):
        self.snapshot['users'][0]['token_version']+=1
        with self.assertRaises(ValueError): module.render(self.snapshot,self.mapping)
        self.setUp();self.snapshot['dictionary'][1]['id']=24
        self.snapshot.pop('sha256');self.snapshot['sha256']=module.digest(self.snapshot);self.mapping['snapshotSha256']=self.snapshot['sha256']
        with self.assertRaises(ValueError): module.render(self.snapshot,self.mapping)
    def test_grant_id_collision_refused(self):
        self.mapping['roles'][1]['settleGrantId']=12
        with self.assertRaises(ValueError): module.render(self.snapshot,self.mapping)
    def test_new_refund_grantee_outside_snapshot_cannot_be_part_of_rerun(self):
        _,states=module.render(self.snapshot,self.mapping)
        self.assertEqual([2,3], [r['id'] for r in states['after']['roles']])
        self.assertEqual(3,len(states['after']['grants']))
        self.mapping['roles'].append(dict(merchantId=1,roleId=4,mode='preserve-both',evidence='later grant',settleGrantId=34))
        with self.assertRaises(ValueError): module.render(self.snapshot,self.mapping)
    def test_unknown_origin_requires_explicit_unchanged_decision(self):
        self.mapping['roles'][1].update(mode='unchanged',evidence='source unresolved; not declared migrated')
        _,states=module.render(self.snapshot,self.mapping)
        self.assertEqual({6},{g['perm_id'] for g in states['after']['grants'] if g['role_id']==3})
    def test_output_literals_do_not_execute_evidence_or_role_names(self):
        self.snapshot['roles'][0]['role_code']="cashier'); DROP TABLE admin_user; --"
        self.snapshot.pop('sha256');self.snapshot['sha256']=module.digest(self.snapshot);self.mapping['snapshotSha256']=self.snapshot['sha256']
        sql,_=module.render(self.snapshot,self.mapping)
        self.assertNotIn('DROP TABLE',sql)

if __name__=='__main__': unittest.main()
