BASE = a
a.hfst: $(BASE).lexc a-part.lexc
	hfst-lexc -o $@ $^
b.hfst: b.lexc b-part.lexc
	hfst-lexc b.lexc b-part.lexc -o $@
