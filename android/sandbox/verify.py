"""Fixed offline Python check invoked as non-root under a second read-only Codex policy."""
import ast,os,runpy,sys,unittest,io

def main(names):
    if not names or os.getuid()!=1001 or not os.statvfs('/workspace').f_flag&os.ST_RDONLY:return 74
    sys.path.insert(0,'/workspace')
    exit_code=72
    for name in names:
        script='/workspace/'+name
        with open(script,'rb') as f:tree=ast.parse(f.read(),script)
        # No matching assertion and no unittest cases is not a passing suite.
        required={t.lineno for t in tree.body if isinstance(t,ast.Assert)}
        seen=set()
        def record(frame,event,arg):
            if event=='line' and frame.f_code.co_filename==script:seen.add(frame.f_lineno)
            return record
        sys.settrace(record)
        try:ns=runpy.run_path(script,run_name='__pocket_check__')
        finally:sys.settrace(None)
        suite=unittest.TestSuite()
        for item in ns.values():
            if isinstance(item,type) and issubclass(item,unittest.TestCase) and item.__module__=='__pocket_check__':
                suite.addTests(unittest.defaultTestLoader.loadTestsFromTestCase(item))
        result=unittest.TextTestRunner(stream=io.StringIO()).run(suite)
        if not result.wasSuccessful():return 73
        if result.skipped or result.expectedFailures or not required.issubset(seen) or not(required or result.testsRun):exit_code=74
    return exit_code

if __name__=='__main__':
    try:rc=main(sys.argv[1:])
    except BaseException:rc=73
    raise SystemExit(rc)
