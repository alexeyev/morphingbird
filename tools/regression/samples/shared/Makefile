LEXC := hfst-lexc
BASE = root.lexc
east.hfst: $(BASE) east.lexc
	cat $^ | $(LEXC) -o $@
west.hfst: $(BASE) west.lexc
	cat $^ | $(LEXC) -o $@
